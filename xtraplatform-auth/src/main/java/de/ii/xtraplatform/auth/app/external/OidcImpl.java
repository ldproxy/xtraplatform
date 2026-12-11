/*
 * Copyright 2023 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.auth.app.external;

import static de.ii.xtraplatform.base.domain.util.LambdaWithException.mayThrow;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.github.azahnen.dagger.annotations.AutoBind;
import de.ii.xtraplatform.auth.domain.Oidc;
import de.ii.xtraplatform.base.domain.AppContext;
import de.ii.xtraplatform.base.domain.AppLifeCycle;
import de.ii.xtraplatform.base.domain.AuthConfiguration;
import de.ii.xtraplatform.base.domain.AuthConfiguration.Login;
import de.ii.xtraplatform.base.domain.LogContext;
import de.ii.xtraplatform.base.domain.resiliency.AbstractVolatile;
import de.ii.xtraplatform.base.domain.resiliency.VolatileRegistry;
import de.ii.xtraplatform.web.domain.Http;
import de.ii.xtraplatform.web.domain.HttpClient;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.SigningKeyResolver;
import io.jsonwebtoken.io.Decoders;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.security.Key;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.RSAPublicKeySpec;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;
import org.immutables.value.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
@AutoBind
@SuppressWarnings({"PMD.AvoidCatchingGenericException", "PMD.CouplingBetweenObjects"})
public class OidcImpl extends AbstractVolatile implements Oidc, AppLifeCycle, SigningKeyResolver {

  private static final Logger LOGGER = LoggerFactory.getLogger(OidcImpl.class);
  private final AuthConfiguration authConfig;
  private final HttpClient httpClient;
  private final ObjectMapper objectMapper;
  private Optional<OidcConfiguration> oidcConfiguration;
  private Map<String, Key> signingKeys;
  private boolean enabled;
  private static final String KEY_KID = "kid";

  @Value.Immutable
  @Value.Style(builder = "new")
  @JsonDeserialize(builder = ImmutableOidcConfiguration.Builder.class)
  interface OidcConfiguration {
    @JsonProperty("issuer")
    URI getIssuerUri();

    @JsonProperty("authorization_endpoint")
    URI getAuthorizationEndpoint();

    @JsonProperty("token_endpoint")
    URI getTokenEndpoint();

    @JsonProperty("userinfo_endpoint")
    URI getUserInfoEndpoint();

    @JsonProperty("end_session_endpoint")
    URI getEndSessionEndpoint();

    @JsonProperty("jwks_uri")
    URI getJwksEndpoint();

    @JsonProperty("grant_types_supported")
    Set<String> getGrantTypes();

    @Value.Lazy
    @JsonIgnore
    default Optional<URI> getOidcConfigurationURI() {
      return Optional.ofNullable(getIssuerUri())
          .map(uri -> uri.resolve("/.well-known/openid-configuration"));
    }
  }

  @Value.Immutable
  @Value.Style(builder = "new")
  @JsonDeserialize(builder = ImmutableOidcCerts.Builder.class)
  @FunctionalInterface
  interface OidcCerts {
    List<Map<String, Object>> getKeys();
  }

  @Inject
  public OidcImpl(AppContext appContext, Http http, VolatileRegistry volatileRegistry) {
    super(volatileRegistry, "app/oidc");
    this.authConfig = appContext.getConfiguration().getAuth();
    this.httpClient = http.getDefaultClient();
    this.objectMapper =
        new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    this.oidcConfiguration = Optional.empty();
    this.signingKeys = Map.of();
    this.enabled = false;
  }

  @Override
  public int getPriority() {
    return 900;
  }

  @Override
  public CompletionStage<Void> onStart(boolean isStartupAsync) {
    onVolatileStart();

    if (authConfig.getOidc().isPresent()) {
      String endpoint = authConfig.getOidc().get().getEndpoint();
      try (InputStream inputStream = httpClient.getAsInputStream(endpoint)) {
        OidcConfiguration oidcConfiguration1 =
            objectMapper.readValue(inputStream, OidcConfiguration.class);

        if (authConfig.getOidc().get().getLogin().isPresent()
            && !oidcConfiguration1.getGrantTypes().contains("authorization_code")) {
          LOGGER.error(
              "OpenID Connect endpoint does not support Authorization Code Flow: {}", endpoint);
          return CompletableFuture.failedFuture(new RuntimeException());
        }

        this.oidcConfiguration = Optional.of(oidcConfiguration1);
        this.enabled = true;
      } catch (Throwable e) {
        LogContext.error(LOGGER, e, "Could not parse OpenID Connect configuration at {}", endpoint);
        setMessage("Could not initialize OIDC: " + e.getMessage());
        return CompletableFuture.failedFuture(e);
      }

      if (!loadSigningKeys()) {
        setMessage("Could not initialize OIDC: could not load signing keys");
        return CompletableFuture.failedFuture(new RuntimeException());
      }
    }

    setState(State.AVAILABLE);

    return CompletableFuture.completedFuture(null);
  }

  private boolean isValidKeyDef(Map<String, Object> keyDef) {
    return keyDef.containsKey(KEY_KID)
        && keyDef.containsKey("kty")
        && keyDef.containsKey("use")
        && keyDef.containsKey("n")
        && keyDef.containsKey("e");
  }

  private Map.Entry<String, Key> toSigningKey(Map<String, Object> keyDef)
      throws InvalidKeySpecException, NoSuchAlgorithmException {
    if (!isValidKeyDef(keyDef)) {
      return null;
    }
    if (!Objects.equals(keyDef.get("kty"), "RSA")) {
      if (LOGGER.isDebugEnabled()) {
        LOGGER.debug(
            "Skipping OIDC key '{}' with type '{}', only 'RSA' is supported.",
            keyDef.get(KEY_KID),
            keyDef.get("kty"));
      }
      return null;
    }
    if (!Objects.equals(keyDef.get("use"), "sig")) {
      if (LOGGER.isDebugEnabled()) {
        LOGGER.debug(
            "Skipping OIDC key '{}' with use '{}', only 'sig' is supported.",
            keyDef.get(KEY_KID),
            keyDef.get("use"));
      }
      return null;
    }
    return Map.entry(
        (String) keyDef.get(KEY_KID),
        parseRsaKey((String) keyDef.get("n"), (String) keyDef.get("e")));
  }

  private boolean loadSigningKeys() {
    if (oidcConfiguration.isPresent()) {
      String certsEndpoint = oidcConfiguration.get().getJwksEndpoint().toString();
      try (InputStream inputStream = httpClient.getAsInputStream(certsEndpoint)) {
        OidcCerts oidcCerts = objectMapper.readValue(inputStream, OidcCerts.class);

        this.signingKeys =
            oidcCerts.getKeys().stream()
                .map(mayThrow(this::toSigningKey))
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

      } catch (Throwable e) {
        LogContext.error(
            LOGGER, e, "Could not parse OpenID Connect certificates at {}", certsEndpoint);
        return false;
      }
    }
    return true;
  }

  private static Key parseRsaKey(String n, String e)
      throws InvalidKeySpecException, NoSuchAlgorithmException {
    BigInteger modulus = new BigInteger(1, Decoders.BASE64URL.decode(n));
    BigInteger publicExponent = new BigInteger(1, Decoders.BASE64URL.decode(e));
    RSAPublicKeySpec rsaPublicKeySpec = new RSAPublicKeySpec(modulus, publicExponent);

    KeyFactory kf = KeyFactory.getInstance("RSA");
    return kf.generatePublic(rsaPublicKeySpec);
  }

  @Override
  public boolean isEnabled() {
    return enabled;
  }

  @Override
  public String getConfigurationUri() {
    return oidcConfiguration
        .flatMap(OidcConfiguration::getOidcConfigurationURI)
        .map(URI::toString)
        .orElse(authConfig.getOidc().map(AuthConfiguration.Oidc::getEndpoint).orElse(null));
  }

  @Override
  public URI getIssuerUri() {
    return oidcConfiguration.map(OidcConfiguration::getIssuerUri).orElse(null);
  }

  @Override
  public URI getLoginUri() {
    return oidcConfiguration.map(OidcConfiguration::getAuthorizationEndpoint).orElse(null);
  }

  @Override
  public URI getTokenUri() {
    return oidcConfiguration.map(OidcConfiguration::getTokenEndpoint).orElse(null);
  }

  @Override
  public URI getLogoutUri() {
    return oidcConfiguration.map(OidcConfiguration::getEndSessionEndpoint).orElse(null);
  }

  @Override
  public String getClientId() {
    return authConfig
        .getOidc()
        .flatMap(AuthConfiguration.Oidc::getLogin)
        .map(Login::getClientId)
        .orElse(null);
  }

  @Override
  public Optional<String> getClientSecret() {
    return authConfig
        .getOidc()
        .flatMap(AuthConfiguration.Oidc::getLogin)
        .flatMap(Login::getClientSecret);
  }

  @Override
  public Map<String, Key> getSigningKeys() {
    return signingKeys;
  }

  @Override
  public Key resolveSigningKey(JwsHeader jwsHeader, Claims claims) {
    return getSigningKey(jwsHeader.getKeyId());
  }

  @Override
  public Key resolveSigningKey(JwsHeader jwsHeader, byte[] bytes) {
    return getSigningKey(jwsHeader.getKeyId());
  }

  private Key getSigningKey(String id) {
    if (!getSigningKeys().containsKey(id)) {
      loadSigningKeys();
    }
    if (!getSigningKeys().containsKey(id)) {
      LOGGER.error("Token has unknown signing key: {}", id);
    }
    return getSigningKeys().get(id);
  }
}
