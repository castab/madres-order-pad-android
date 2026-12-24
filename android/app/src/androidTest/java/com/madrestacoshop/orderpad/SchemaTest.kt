package com.madrestacoshop.orderpad

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.madrestacoshop.orderpad.data.OrderDatabase
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

private const val NAME = "schema-v1.db"

class SchemaTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), OrderDatabase::class.java)

    /**
     * A database built from the exported version 1 schema must open with the
     * current code. A later version has to add a migration and extend this test.
     */
    @Test
    fun theExportedSchemaOpens() = onMain {
        freshDatabase(NAME)
        helper.createDatabase(NAME, 1).close()
        val db = OrderDatabase.open(InstrumentationRegistry.getInstrumentation().targetContext, NAME)
        assertNull(db.orderDao().station())
        db.close()
    }
}
