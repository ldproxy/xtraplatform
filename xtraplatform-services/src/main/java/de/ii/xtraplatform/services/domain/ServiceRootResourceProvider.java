/*
 * Copyright 2026 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.services.domain;

import com.github.azahnen.dagger.annotations.AutoMultiBind;
import de.ii.xtraplatform.web.domain.URICustomizer;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A resource at the root of the deployment that describes all services, for example {@code
 * robots.txt}, {@code llms.txt}, {@code sitemap.xml} or a resource under {@code .well-known}.
 */
@AutoMultiBind
public interface ServiceRootResourceProvider {

  String ROBOTS_TXT = "robots.txt";
  String LLMS_TXT = "llms.txt";
  String SITEMAP_XML = "sitemap.xml";
  String WELL_KNOWN = ".well-known";

  /**
   * @return the path of the resource relative to the root, e.g. {@code robots.txt} or {@code
   *     .well-known/api-catalog}
   */
  String getPath();

  /**
   * @param services all services of the deployment
   * @param rootUri the external URI of the root, without query parameters and without a trailing
   *     slash
   * @param queryParameters the query parameters of the request
   * @return the response, or an empty optional if the resource is not available in this deployment
   */
  Optional<Response> getResource(
      List<ServiceData> services, URICustomizer rootUri, Map<String, String> queryParameters);
}
