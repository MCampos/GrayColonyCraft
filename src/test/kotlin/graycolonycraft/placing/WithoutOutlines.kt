package graycolonycraft.placing

import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext

/**
 * Before each test: nobody sees the outlines of unfinished buildings unless he turns them on. MockBukkit cannot show a block to one player only, and a test that
 * comes to something it cannot do is skipped and not red. [GhostsTest] turns them on. JUnit finds this one by META-INF/services.
 */
class WithoutOutlines : BeforeEachCallback {
    override fun beforeEach(context: ExtensionContext) {
        outlinesAtFirst = false
    }
}
