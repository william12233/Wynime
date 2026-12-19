package com.wynime.source.plugin.api

import kotlin.jvm.internal.DefaultConstructorMarker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SourcePluginAbiTest {
    @Test
    fun legacySourceHttpRequestConstructorsAreEmitted() {
        assertLegacyConstructors(
            SourceHttpRequest::class.java,
            String::class.java,
            String::class.java,
            Map::class.java,
            ByteArray::class.java,
        )
    }

    @Test
    fun allChangedPublicDataTypesKeepLegacyConstructors() {
        assertLegacyConstructors(
            SourceSearchRequest::class.java,
            String::class.java,
            Int::class.javaPrimitiveType!!,
        )
        assertLegacyConstructors(
            SourceResolveRequest::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Float::class.javaObjectType,
            String::class.java,
            String::class.java,
        )
        assertLegacyConstructors(
            SourceHttpResponse::class.java,
            Int::class.javaPrimitiveType!!,
            String::class.java,
            Map::class.java,
            ByteArray::class.java,
        )
        // API 3 constructors of the types extended in API 4, so plugins
        // compiled against API 3 keep linking on an API 4 host.
        assertLegacyConstructors(
            SourcePluginMetadata::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType!!,
            String::class.java,
            Set::class.java,
            List::class.java,
        )
        assertLegacyConstructors(
            SourceSubject::class.java,
            String::class.java,
            String::class.java,
            List::class.java,
            String::class.java,
            String::class.java,
        )
        // No default parameters in the API 3 constructor, so no synthetic
        // DefaultConstructorMarker overload exists for this type.
        assertNotNull(
            SourceSubjectDetails::class.java.getConstructor(
                SourceSubject::class.java,
                List::class.java,
            ),
        )
    }

    @Test
    fun browseMethodsAreInterfaceDefaults() {
        // Real JVM default methods let API 3 plugin classes, which do not
        // implement the browse methods, load on an API 4 host.
        val methods = SourcePlugin::class.java.methods.filter {
            it.name in setOf("browseHome", "listCategories", "browse")
        }
        assertEquals(3, methods.size)
        assertTrue(methods.all { it.isDefault })
    }

    private fun assertLegacyConstructors(type: Class<*>, vararg parameters: Class<*>) {
        assertNotNull(type.getConstructor(*parameters))
        assertNotNull(type.getConstructor(*parameters, Int::class.javaPrimitiveType!!, DefaultConstructorMarker::class.java))
    }
}
