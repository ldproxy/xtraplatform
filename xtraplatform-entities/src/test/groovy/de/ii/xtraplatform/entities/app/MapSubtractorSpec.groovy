/*
 * Copyright 2026 interactive instruments GmbH
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package de.ii.xtraplatform.entities.app

import spock.lang.Specification

class MapSubtractorSpec extends Specification {

    static final Map<String, String> LIST_ENTRY_KEYS = [api: 'buildingBlock']

    def "list entry that only differs by settings added on the right is dropped (keepIndexes=#keepIndexes)"() {
        given:
        def data = [api: [[buildingBlock: 'QUERYABLES', enabled: true]]]
        def defaults = [api: [[buildingBlock: 'QUERYABLES', enabled: true, caching: [:]]]]

        when:
        def result = MapSubtractor.subtract(data, defaults, [], LIST_ENTRY_KEYS, keepIndexes)

        then:
        result == [api: []]

        where:
        keepIndexes << [false, true]
    }

    def "key-only entry is dropped without affecting the other entries"() {
        given:
        def data = [api: [
                [buildingBlock: 'QUERYABLES', enabled: true],
                [buildingBlock: 'TILES', enabled: true],
                [buildingBlock: 'STYLES', enabled: true, legacy: 'x'],
        ]]
        def defaults = [api: [
                [buildingBlock: 'QUERYABLES', enabled: true, caching: [:]],
                [buildingBlock: 'TILES', enabled: true],
                [buildingBlock: 'STYLES', enabled: true],
        ]]

        when:
        def result = MapSubtractor.subtract(data, defaults, [], LIST_ENTRY_KEYS, true)

        then:
        result == [api: [[buildingBlock: 'STYLES', legacy: 'x']]]
    }

    def "list entry with remaining settings is replaced by its difference"() {
        given:
        def data = [api: [[buildingBlock: 'STYLES', enabled: true, legacy: 'x']]]
        def defaults = [api: [[buildingBlock: 'STYLES', enabled: true, caching: [:]]]]

        when:
        def result = MapSubtractor.subtract(data, defaults, [], LIST_ENTRY_KEYS, false)

        then:
        result == [api: [[buildingBlock: 'STYLES', legacy: 'x']]]
    }
}
