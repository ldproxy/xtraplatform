package de.ii.xtraplatform.services.app

import de.ii.xtraplatform.services.domain.ServiceData
import de.ii.xtraplatform.services.domain.ServiceListingProvider
import de.ii.xtraplatform.web.domain.URICustomizer
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import java.security.Principal
import spock.lang.Specification

class ServicesEndpointSpec extends Specification {

    def 'version redirect path: #description'() {
        expect:
        ServicesEndpoint.buildVersionRedirectPath(basePath, requestPath, id, 1) == expected

        where:
        description                              | basePath  | requestPath                | id          || expected
        'externalUrl with path prefix'           | '/api/'   | '/buildings'               | 'buildings' || '/api/buildings/v1'
        'externalUrl with path prefix, slash'    | '/api/'   | '/buildings/'              | 'buildings' || '/api/buildings/v1/'
        'prefix without trailing slash'          | '/api'    | '/buildings/'              | 'buildings' || '/api/buildings/v1/'
        'externalUrl without path'               | '/'       | '/roads/'                  | 'roads'     || '/roads/v1/'
        'no externalUrl'                         | ''        | '/roads'                   | 'roads'     || '/roads/v1'
        'null base path'                         | null      | '/roads'                   | 'roads'     || '/roads/v1'
        'sub resource'                           | '/api/'   | '/roads/collections'       | 'roads'     || '/api/roads/v1/collections'
        'id also used as collection id'          | '/api/'   | '/roads/collections/roads' | 'roads'     || '/api/roads/v1/collections/roads'
        'id is prefix of other segment'          | '/api/'   | '/foo/collections/foobar'  | 'foo'       || '/api/foo/v1/collections/foobar'
    }

    static final Map<String, MediaType> AVAILABLE = [json: MediaType.APPLICATION_JSON_TYPE, html: MediaType.TEXT_HTML_TYPE]

    static final MediaType MARKDOWN = new MediaType('text', 'markdown', [charset: 'utf-8'])

    def 'service listing media type: #description'() {
        expect:
        ServicesEndpoint.selectMediaType(f, null, accept.collect { MediaType.valueOf(it) }, userAgent, AVAILABLE) == Optional.ofNullable(expected)

        where:
        description                       | f      | accept                                                   | userAgent                  || expected
        'no Accept header'                | null   | []                                                       | null                       || MediaType.APPLICATION_JSON_TYPE
        'wildcard'                        | null   | ['*/*']                                                  | null                       || MediaType.APPLICATION_JSON_TYPE
        'wildcard, site verification'     | null   | ['*/*']                                                  | 'Google-Site-Verification' || MediaType.TEXT_HTML_TYPE
        'browser'                         | null   | ['text/html', 'application/xml;q=0.9', '*/*;q=0.8']      | null                       || MediaType.TEXT_HTML_TYPE
        'json'                            | null   | ['application/json']                                     | null                       || MediaType.APPLICATION_JSON_TYPE
        'unavailable type, html fallback' | null   | ['text/markdown', 'text/html;q=0.9']                     | null                       || MediaType.TEXT_HTML_TYPE
        'unavailable type, wildcard'      | null   | ['application/xml', '*/*;q=0.1']                         | null                       || MediaType.APPLICATION_JSON_TYPE
        'subtype wildcard'                | null   | ['text/*']                                               | null                       || MediaType.TEXT_HTML_TYPE
        'unavailable type only'           | null   | ['text/markdown']                                        | null                       || null
        'f parameter wins'                | 'html' | ['application/json']                                     | null                       || MediaType.TEXT_HTML_TYPE
        'unknown f parameter'             | 'md'   | ['application/json']                                     | null                       || MediaType.APPLICATION_JSON_TYPE
    }

    def 'service listing media type from provider formats: #description'() {
        given:
        Map<String, MediaType> formats = ServicesEndpoint.getFormats([provider(MediaType.TEXT_HTML_TYPE, null), provider(MARKDOWN, 'md')])

        expect:
        ServicesEndpoint.selectMediaType(f, null, accept.collect { MediaType.valueOf(it) }, null, formats) == Optional.ofNullable(expected)

        where:
        description               | f          | accept               || expected
        'f of a provider'         | 'md'       | ['text/html']        || MARKDOWN
        'default f of a provider' | 'html'     | ['application/json'] || MediaType.TEXT_HTML_TYPE
        'json without provider'   | 'json'     | []                   || MediaType.APPLICATION_JSON_TYPE
        'accept with parameter'   | null       | ['text/markdown']    || MARKDOWN
        'subtype is not the f'    | 'markdown' | ['text/html']        || MediaType.TEXT_HTML_TYPE
    }

    static ServiceListingProvider provider(MediaType type, String formatParameter) {
        new ServiceListingProvider() {
            @Override
            MediaType getMediaType() {
                return type
            }

            @Override
            String getFormatParameter() {
                return formatParameter ?: type.getSubtype()
            }

            @Override
            Response getServiceListing(List<ServiceData> services, URICustomizer uriCustomizer, Map<String, String> queryParameters, Optional<Principal> user) {
                return Response.ok().build()
            }
        }
    }

    def 'root URI of root resource: #description'() {
        expect:
        ServicesEndpoint.toRootUri(new URICustomizer(requestUri), path).toString() == expected

        where:
        description           | requestUri                                              | path                     || expected
        'robots.txt'          | 'https://example.com/robots.txt'                        | 'robots.txt'             || 'https://example.com'
        'well-known'          | 'https://example.com/.well-known/api-catalog'           | '.well-known/api-catalog' || 'https://example.com'
        'path prefix'         | 'https://example.com/prefix/.well-known/api-catalog'    | '.well-known/api-catalog' || 'https://example.com/prefix'
        'query parameters'    | 'https://example.com/prefix/llms.txt?f=txt'             | 'llms.txt'               || 'https://example.com/prefix'
    }
}
