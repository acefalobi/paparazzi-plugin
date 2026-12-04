package com.getyourguide.paparazzi

import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import org.jetbrains.uast.UFile
import org.jetbrains.uast.toUElement

class PaparazziClassDetectionTest : LightJavaCodeInsightFixtureTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addClass("package app.cash.paparazzi; public final class Paparazzi {}")
        myFixture.addClass(
            """
            package com.example;

            import app.cash.paparazzi.Paparazzi;

            public final class SharedPaparazzi {
                public static Paparazzi create() { return new Paparazzi(); }
            }
            """.trimIndent()
        )
        myFixture.addClass(
            """
            package com.example;

            public abstract class BaseSnapshotTest {
                public app.cash.paparazzi.Paparazzi paparazzi = SharedPaparazzi.create();
            }
            """.trimIndent()
        )
    }

    fun testKotlinClassImportingPaparazzi() {
        assertTrue(
            isPaparazziClass(
                "DirectTest.kt",
                """
                package com.example

                import app.cash.paparazzi.Paparazzi

                class DirectTest {
                    val paparazzi = Paparazzi()
                }
                """
            )
        )
    }

    fun testKotlinClassUsingSharedFactory() {
        assertTrue(
            isPaparazziClass(
                "FactoryTest.kt",
                """
                package com.example

                class FactoryTest {
                    val paparazzi = SharedPaparazzi.create()
                }
                """
            )
        )
    }

    fun testJavaClassUsingSharedFactory() {
        assertTrue(
            isPaparazziClass(
                "JavaFactoryTest.java",
                """
                package com.example;

                public class JavaFactoryTest {
                    public app.cash.paparazzi.Paparazzi paparazzi = SharedPaparazzi.create();
                }
                """
            )
        )
    }

    fun testKotlinClassInheritingPaparazziField() {
        assertTrue(
            isPaparazziClass(
                "InheritedTest.kt",
                """
                package com.example

                class InheritedTest : BaseSnapshotTest()
                """
            )
        )
    }

    fun testKotlinClassWithoutPaparazzi() {
        assertFalse(
            isPaparazziClass(
                "PlainTest.kt",
                """
                package com.example

                class PlainTest {
                    val count = 1
                }
                """
            )
        )
    }

    private fun isPaparazziClass(fileName: String, text: String): Boolean {
        val file = myFixture.configureByText(fileName, text.trimIndent())
        val uClass = (file.toUElement() as UFile).classes.single()
        return uClass.isPaparazziClass()
    }
}
