/*
 * Copyright 2015-2020 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.services.app;

import com.github.azahnen.dagger.annotations.AutoBind;
import com.google.common.base.Joiner;
import dagger.Lazy;
import de.ii.xtraplatform.base.domain.LogContext;
import de.ii.xtraplatform.base.domain.LogContext.MARKER;
import de.ii.xtraplatform.entities.domain.EntityRegistry;
import de.ii.xtraplatform.services.domain.Service;
import de.ii.xtraplatform.services.domain.ServiceData;
import de.ii.xtraplatform.services.domain.ServiceEndpoint;
import de.ii.xtraplatform.services.domain.ServiceInjectableContext;
import de.ii.xtraplatform.services.domain.ServiceListingProvider;
import de.ii.xtraplatform.services.domain.ServiceRootResourceProvider;
import de.ii.xtraplatform.services.domain.ServicesContext;
import de.ii.xtraplatform.web.domain.Endpoint;
import de.ii.xtraplatform.web.domain.ForwardedUri;
import de.ii.xtraplatform.web.domain.LoginHandler;
import de.ii.xtraplatform.web.domain.MediaTypeCharset;
import de.ii.xtraplatform.web.domain.StaticResourceHandler;
import de.ii.xtraplatform.web.domain.URICustomizer;
import io.dropwizard.jersey.caching.CacheControl;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author zahnen
 */
@Singleton
@AutoBind
@Hidden
@Path("/")
@Produces(MediaTypeCharset.APPLICATION_JSON_UTF8)
@SuppressWarnings({"PMD.GodClass", "PMD.CouplingBetweenObjects"})
public class ServicesEndpoint implements Endpoint {

  private static final Logger LOGGER = LoggerFactory.getLogger(ServicesEndpoint.class);

  private final EntityRegistry entityRegistry;
  private final ServiceInjectableContext serviceContext;
  private final ServicesContext servicesContext;
  private final StaticResourceHandler staticResourceHandler;
  private final Lazy<Set<LoginHandler>> loginHandler;

  private final Lazy<Set<ServiceEndpoint>> serviceResources;
  private final Lazy<Set<ServiceListingProvider>> serviceListingProviders;
  private final Lazy<Set<ServiceRootResourceProvider>> serviceRootResourceProviders;

  @Inject
  public ServicesEndpoint(
      EntityRegistry entityRegistry,
      ServicesContext servicesContext,
      ServiceInjectableContext serviceContext,
      StaticResourceHandler staticResourceHandler,
      Lazy<Set<LoginHandler>> loginHandler,
      Lazy<Set<ServiceEndpoint>> serviceResources,
      Lazy<Set<ServiceListingProvider>> serviceListingProviders,
      Lazy<Set<ServiceRootResourceProvider>> serviceRootResourceProviders) {
    this.entityRegistry = entityRegistry;
    this.servicesContext = servicesContext;
    this.serviceContext = serviceContext;
    this.staticResourceHandler = staticResourceHandler;
    this.loginHandler = loginHandler;
    this.serviceResources = serviceResources;
    this.serviceListingProviders = serviceListingProviders;
    this.serviceRootResourceProviders = serviceRootResourceProviders;
  }

  @GET
  @Produces(MediaType.WILDCARD)
  public Response getServices(
      @QueryParam("callback") String callback,
      @QueryParam("f") String f,
      @Context UriInfo uriInfo,
      @Context ContainerRequestContext containerRequestContext) {
    openLoggingContext(containerRequestContext);

    List<ServiceData> services = getServiceData();

    List<ServiceListingProvider> providers =
        serviceListingProviders.get().stream().filter(ServiceListingProvider::isEnabled).toList();

    if (providers.isEmpty()) {
      return Response.ok().entity(services).build();
    }

    MediaType mediaType =
        selectMediaType(
                f,
                containerRequestContext.getMediaType(),
                containerRequestContext.getAcceptableMediaTypes(),
                containerRequestContext.getHeaderString(HttpHeaders.USER_AGENT),
                getFormats(providers))
            .orElseThrow(NotAcceptableException::new);

    Optional<ServiceListingProvider> provider =
        providers.stream()
            .filter(
                serviceListingProvider ->
                    Objects.equals(mediaType, serviceListingProvider.getMediaType()))
            .findFirst();

    if (provider.isPresent()) {
      Optional<Principal> user =
          Optional.ofNullable(containerRequestContext.getSecurityContext().getUserPrincipal());

      try (Response serviceListing =
          provider
              .get()
              .getServiceListing(
                  services,
                  getRootUri(containerRequestContext),
                  getQueryParameters(containerRequestContext),
                  user)) {
        return Response.fromResponse(serviceListing)
            .type(mediaType)
            .header(HttpHeaders.VARY, HttpHeaders.ACCEPT)
            .build();
      }
    }

    return Response.ok().entity(services).build();
  }

  @GET
  @Path(ServiceRootResourceProvider.ROBOTS_TXT)
  @Produces(MediaType.WILDCARD)
  public Response getRobotsTxt(@Context ContainerRequestContext containerRequestContext) {
    return getRootResource(ServiceRootResourceProvider.ROBOTS_TXT, containerRequestContext);
  }

  @GET
  @Path(ServiceRootResourceProvider.LLMS_TXT)
  @Produces(MediaType.WILDCARD)
  public Response getLlmsTxt(@Context ContainerRequestContext containerRequestContext) {
    return getRootResource(ServiceRootResourceProvider.LLMS_TXT, containerRequestContext);
  }

  @GET
  @Path(ServiceRootResourceProvider.SITEMAP_XML)
  @Produces(MediaType.WILDCARD)
  public Response getSitemapXml(@Context ContainerRequestContext containerRequestContext) {
    return getRootResource(ServiceRootResourceProvider.SITEMAP_XML, containerRequestContext);
  }

  @GET
  @Path(ServiceRootResourceProvider.WELL_KNOWN + "/{path: .+}")
  @Produces(MediaType.WILDCARD)
  public Response getWellKnownResource(
      @PathParam("path") String path, @Context ContainerRequestContext containerRequestContext) {
    return getRootResource(
        ServiceRootResourceProvider.WELL_KNOWN + "/" + path, containerRequestContext);
  }

  private Response getRootResource(String path, ContainerRequestContext containerRequestContext) {
    openLoggingContext(containerRequestContext);

    ServiceRootResourceProvider provider =
        serviceRootResourceProviders.get().stream()
            .filter(candidate -> Objects.equals(candidate.getPath(), path))
            .findFirst()
            .orElseThrow(NotFoundException::new);

    return provider
        .getResource(
            getServiceData(),
            toRootUri(getRootUri(containerRequestContext), path),
            getQueryParameters(containerRequestContext))
        .orElseThrow(NotFoundException::new);
  }

  /** The request URI of a root resource ends with its path, the provider gets the root URI. */
  static URICustomizer toRootUri(URICustomizer requestUri, String path) {
    return requestUri
        .clearParameters()
        .ensureNoTrailingSlash()
        .removeLastPathSegments(path.split("/").length)
        .ensureNoTrailingSlash();
  }

  private List<ServiceData> getServiceData() {
    return entityRegistry.getEntitiesForType(Service.class).stream()
        .map(Service::getData)
        // .filter(serviceData -> !serviceData.hasError())
        .collect(Collectors.toList());
  }

  private URICustomizer getRootUri(ContainerRequestContext containerRequestContext) {
    return ForwardedUri.from(containerRequestContext, servicesContext)
        .clearParameters()
        .ensureNoTrailingSlash();
  }

  private static Map<String, String> getQueryParameters(
      ContainerRequestContext containerRequestContext) {
    return containerRequestContext.getUriInfo().getQueryParameters().entrySet().stream()
        .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().get(0)));
  }

  @GET
  @Path("/{service}" + StaticResourceHandler.PREFIX + "/{file: .+}")
  @Produces(MediaType.WILDCARD)
  public Response getAsset(
      @PathParam("file") String file,
      @Context final HttpServletRequest request,
      @Context final HttpServletResponse response) {
    boolean handled = staticResourceHandler.handle(file, request, response);

    if (handled) {
      return Response.ok().build();
    }

    return Response.status(Response.Status.NOT_FOUND).build();
  }

  @GET
  @Path("/{service}/v{version}" + StaticResourceHandler.PREFIX + "/{file: .+}")
  @Produces(MediaType.WILDCARD)
  public Response getVersionedAsset(
      @PathParam("file") String file,
      @Context final HttpServletRequest request,
      @Context final HttpServletResponse response) {
    return getAsset(file, request, response);
  }

  @GET
  @Path(LoginHandler.PATH_LOGIN)
  @Produces(MediaType.TEXT_HTML)
  @CacheControl(maxAge = 3600)
  public Response getLogin(
      @QueryParam(LoginHandler.PARAM_LOGIN_REDIRECT_URI) String redirectUri,
      @QueryParam(LoginHandler.PARAM_LOGIN_SCOPES) String scopes,
      @Context ContainerRequestContext containerRequestContext) {
    if (loginHandler.get().isEmpty()) {
      throw new NotFoundException();
    }

    return loginHandler
        .get()
        .iterator()
        .next()
        .handle(
            containerRequestContext,
            redirectUri,
            scopes,
            servicesContext.getUri().getPath(),
            false,
            null,
            null);
  }

  @GET
  @Path(LoginHandler.PATH_CALLBACK)
  @Produces(MediaType.TEXT_HTML)
  @CacheControl(maxAge = 3600)
  public Response getCallback(
      @QueryParam(LoginHandler.PARAM_CALLBACK_STATE) String state,
      @QueryParam(LoginHandler.PARAM_LOGIN_REDIRECT_URI) String redirectUri,
      @QueryParam(LoginHandler.PARAM_CALLBACK_TOKEN) String token,
      @Context ContainerRequestContext containerRequestContext) {
    if (loginHandler.get().isEmpty()) {
      throw new NotFoundException();
    }

    return loginHandler
        .get()
        .iterator()
        .next()
        .handle(
            containerRequestContext,
            redirectUri,
            null,
            servicesContext.getUri().getPath(),
            true,
            state,
            token);
  }

  @GET
  @Path(LoginHandler.PATH_LOGOUT)
  @Produces(MediaType.TEXT_HTML)
  public Response getLogout(
      @QueryParam(LoginHandler.PARAM_LOGOUT_REDIRECT_URI) String redirectUri,
      @Context ContainerRequestContext containerRequestContext) {
    if (loginHandler.get().isEmpty()) {
      throw new NotFoundException();
    }

    return loginHandler.get().iterator().next().logout(containerRequestContext, redirectUri);
  }

  @Path("/{service}/")
  public ServiceEndpoint getServiceResource(
      @PathParam("service") String id,
      @QueryParam("callback") String callback,
      @Context ContainerRequestContext containerRequestContext) {
    return getVersionedServiceResource(id, callback, containerRequestContext, null);
  }

  @Path("/{service}/v{version}/")
  public ServiceEndpoint getVersionedServiceResource(
      @PathParam("service") String id,
      @QueryParam("callback") String callback,
      @Context ContainerRequestContext containerRequestContext,
      @PathParam("version") Integer version) {

    Service service = getService(id);

    if (service.getData().getApiVersion().isPresent()) {
      Integer apiVersion = service.getData().getApiVersion().get();

      if (Objects.isNull(version)) {
        String redirectPath =
            buildVersionRedirectPath(
                getExternalUri().map(URI::getPath).orElse(null),
                containerRequestContext.getUriInfo().getAbsolutePath().getPath(),
                id,
                apiVersion);
        URI redirectUri =
            containerRequestContext
                .getUriInfo()
                .getRequestUriBuilder()
                .replacePath(redirectPath)
                .build();

        throw new WebApplicationException(Response.temporaryRedirect(redirectUri).build());
      } else if (!Objects.equals(apiVersion, version)) {
        throw new NotFoundException();
      }
    } else if (Objects.nonNull(version)) {
      throw new NotFoundException();
    }

    openLoggingContext(id, version, containerRequestContext);

    serviceContext.inject(containerRequestContext, service);

    return getServiceResource(service);
  }

  private ServiceEndpoint getServiceResource(Service s) {
    return serviceResources.get().stream()
        .filter(
            serviceEndpoint -> Objects.equals(s.getServiceType(), serviceEndpoint.getServiceType()))
        .findFirst()
        .orElseThrow();
  }

  private Service getService(String id) {
    Optional<Service> s = entityRegistry.getEntity(Service.class, id);

    if (s.isEmpty() /*|| s.get().getData().hasError()*/) {
      throw new NotFoundException();
    }

    return s.get();
  }

  static String buildVersionRedirectPath(
      String basePath, String requestPath, String id, int apiVersion) {
    // only replace the service id path segment, not other occurrences of the id in the path
    String versionedPath =
        requestPath.replaceFirst(
            "/" + Pattern.quote(id) + "(?=/|$)",
            Matcher.quoteReplacement(String.format("/%s/v%d", id, apiVersion)));

    if (Objects.isNull(basePath) || basePath.isEmpty()) {
      return versionedPath;
    }

    // the external uri always ends with a slash, avoid "//" in the redirect
    String base = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;

    return base + versionedPath;
  }

  private Optional<URI> getExternalUri() {
    return Optional.of(servicesContext.getUri());
  }

  /**
   * The media types of the service listings by their value of the query parameter {@code f}; "json"
   * and "html" select JSON and HTML unless a provider claims them.
   */
  static Map<String, MediaType> getFormats(Collection<ServiceListingProvider> providers) {
    Map<String, MediaType> formats = new LinkedHashMap<>();
    providers.forEach(
        provider -> formats.putIfAbsent(provider.getFormatParameter(), provider.getMediaType()));
    formats.putIfAbsent("json", MediaType.APPLICATION_JSON_TYPE);
    formats.putIfAbsent("html", MediaType.TEXT_HTML_TYPE);
    return formats;
  }

  /**
   * Selects the media type of the service listing. The query parameter {@code f} takes precedence,
   * then the acceptable media types in the order of their quality. A wildcard selects JSON, or HTML
   * for the Google site verification. An empty result means that no available media type is
   * acceptable.
   */
  static Optional<MediaType> selectMediaType(
      String f,
      MediaType requestMediaType,
      List<MediaType> acceptableTypes,
      String userAgent,
      Map<String, MediaType> formats) {
    if (Objects.nonNull(f) && formats.containsKey(f)) {
      return Optional.of(formats.get(f));
    }

    if (Objects.nonNull(requestMediaType)) {
      return Optional.of(requestMediaType);
    }

    if (acceptableTypes.isEmpty()) {
      return Optional.of(defaultMediaType(userAgent));
    }

    for (MediaType acceptable : acceptableTypes) {
      if (acceptable.isWildcardType() && acceptable.isWildcardSubtype()) {
        return Optional.of(defaultMediaType(userAgent));
      }

      Optional<MediaType> match =
          formats.values().stream().filter(acceptable::isCompatible).findFirst();
      if (match.isPresent()) {
        return match;
      }
    }

    return Optional.empty();
  }

  private static MediaType defaultMediaType(String userAgent) {
    if (Objects.nonNull(userAgent)
        && userAgent.toLowerCase(Locale.ROOT).contains("google-site-verification")) {
      return MediaType.TEXT_HTML_TYPE;
    }

    return MediaType.APPLICATION_JSON_TYPE;
  }

  private void openLoggingContext(ContainerRequestContext containerRequestContext) {
    openLoggingContext(null, null, containerRequestContext);
  }

  private void openLoggingContext(
      String serviceId, Integer version, ContainerRequestContext containerRequestContext) {
    setupServiceContext(serviceId);
    setupRequestLogging(serviceId, version, containerRequestContext);
    logRequestUser(containerRequestContext);
    logRequestHeaders(containerRequestContext);
    logRequestBody(containerRequestContext);
  }

  private void setupServiceContext(String serviceId) {
    if (Objects.nonNull(serviceId)) {
      LogContext.put(LogContext.CONTEXT.SERVICE, serviceId);
    } else {
      LogContext.remove(LogContext.CONTEXT.SERVICE);
    }
  }

  private void setupRequestLogging(
      String serviceId, Integer version, ContainerRequestContext containerRequestContext) {
    String uuid = LogContext.generateRandomUuid().toString();
    containerRequestContext.setProperty("REQUEST_ID", uuid);

    if (LOGGER.isDebugEnabled() || LOGGER.isDebugEnabled(MARKER.REQUEST)) {
      LogContext.put(LogContext.CONTEXT.REQUEST, uuid);

      LOGGER.debug(
          MARKER.REQUEST,
          "Processing request: {} {}",
          containerRequestContext.getMethod(),
          formatUri(containerRequestContext.getUriInfo().getRequestUri(), serviceId, version));
    } else {
      LogContext.remove(LogContext.CONTEXT.REQUEST);
    }
  }

  private void logRequestUser(ContainerRequestContext containerRequestContext) {
    if (LOGGER.isDebugEnabled(MARKER.REQUEST_USER)) {
      Principal principal = containerRequestContext.getSecurityContext().getUserPrincipal();

      if (Objects.nonNull(principal)) {
        LOGGER.debug(MARKER.REQUEST_USER, "Request user: {}", principal.getName());
      } else {
        LOGGER.debug(MARKER.REQUEST_USER, "Request user: null");
      }
    }
  }

  private void logRequestHeaders(ContainerRequestContext containerRequestContext) {
    if (LOGGER.isDebugEnabled(MARKER.REQUEST_HEADER)) {
      String headers =
          Joiner.on("\n  ").withKeyValueSeparator(": ").join(containerRequestContext.getHeaders());

      LOGGER.debug(MARKER.REQUEST_HEADER, "Request headers: \n  {}", headers);
    }
  }

  private void logRequestBody(ContainerRequestContext containerRequestContext) {
    if (LOGGER.isDebugEnabled(MARKER.REQUEST_BODY) && containerRequestContext.hasEntity()) {
      try {
        containerRequestContext.getEntityStream().mark(Integer.MAX_VALUE);
        String body =
            new String(
                containerRequestContext.getEntityStream().readAllBytes(), StandardCharsets.UTF_8);
        containerRequestContext.getEntityStream().reset();

        LOGGER.debug(MARKER.REQUEST_BODY, "Request body: \n  {}", body);
      } catch (IOException e) {
        // ignore
      }
    }
  }

  private static String formatUri(URI uri, String serviceId, Integer version) {
    String path = uri.getPath();

    if (Objects.nonNull(serviceId)) {
      path = path.substring(path.indexOf(serviceId) + serviceId.length());
    }
    if (Objects.nonNull(version)) {
      String versionString = "v" + version;
      path = path.substring(path.indexOf(versionString) + versionString.length());
    }

    if (path.isEmpty()) {
      path = "/";
    }

    if (uri.getQuery() == null) {
      return path;
    }

    return path + "?" + uri.getQuery();
  }
}
