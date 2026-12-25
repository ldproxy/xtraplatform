/*
 * Copyright 2018-2020 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.services.domain;

import com.github.azahnen.dagger.annotations.AutoMultiBind;
import de.ii.xtraplatform.web.domain.URICustomizer;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * @author zahnen
 */
@AutoMultiBind
public interface ServiceListingProvider {
  MediaType getMediaType();

  /**
   * The value of the query parameter {@code f} that selects this service listing, by default the
   * subtype of the media type.
   */
  default String getFormatParameter() {
    return getMediaType().getSubtype();
  }

  /** A disabled provider is not offered, the media type is then negotiated among the others. */
  default boolean isEnabled() {
    return true;
  }

  Response getServiceListing(
      List<ServiceData> services,
      URICustomizer uriCustomizer,
      Map<String, String> queryParameters,
      Optional<Principal> user);
}
