package com.parinherm

import com.parinherm.entity.schema.SchemaBuilder
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class ConklinConnectionTest {
    @Test
    fun namedInstancesDoNotSpecifyAPort() {
        val options = "databaseName=ConklinCentral;integratedSecurity=true;encrypt=true;trustServerCertificate=true;"
        assertEquals("jdbc:sqlserver://localhost\\sqlexpress;$options", SchemaBuilder.conklinUrl(".\\sqlexpress"))
        assertEquals("jdbc:sqlserver://localhost\\localtest;$options", SchemaBuilder.conklinUrl(".\\localtest"))
        assertEquals("jdbc:sqlserver://servervm-wdevp.conklin.com:1433;$options", SchemaBuilder.conklinUrl("servervm-wdevp.conklin.com"))
    }

    @Test
    fun switchingEnvironmentsPreservesApplicationDatabase() {
        val previousDefault = TransactionManager.defaultDatabase
        val applicationDb = Database.connect("jdbc:sqlite::memory:")
        TransactionManager.defaultDatabase = applicationDb
        try {
            val local = SchemaBuilder.connectConklin(".\\sqlexpress")
            val dev = SchemaBuilder.connectConklin("servervm-wdevp.conklin.com")

            assertNotSame(local, dev)
            assertSame(dev, SchemaBuilder.conklinDb)
            assertSame(applicationDb, TransactionManager.defaultDatabase)
            assertEquals(1, transaction { exec("SELECT 1") { rs -> rs.next(); rs.getInt(1) } })
            assertSame(local, SchemaBuilder.connectConklin(".\\sqlexpress"))
            assertSame(applicationDb, TransactionManager.defaultDatabase)
        } finally {
            SchemaBuilder.close()
            TransactionManager.closeAndUnregister(applicationDb)
            TransactionManager.defaultDatabase = previousDefault
        }
    }
}
