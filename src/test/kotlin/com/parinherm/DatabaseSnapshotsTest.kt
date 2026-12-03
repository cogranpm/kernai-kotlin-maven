package com.parinherm

import com.parinherm.entity.utilities.DatabaseSnapshots
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.junit.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DatabaseSnapshotsTest {
    @Test
    fun createIncludesEveryDataFileAndEscapesNames() {
        val sql = SqlServerStub(snapshotExists = false, files = listOf(
            listOf(1, "Data]One", "C:\\sql\\o'brien\\main.mdf"),
            listOf(2, "DataTwo", "/var/sql/other.ndf")
        ))
        withDatabase(sql) { database ->
            assertTrue(DatabaseSnapshots.createSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot"))
        }

        assertEquals("master", sql.catalog)
        assertTrue(sql.autoCommit)
        assertEquals(
            "CREATE DATABASE [ConklinCentralSnapshot] ON " +
                "(NAME=[Data]]One], FILENAME=N'C:\\sql\\o''brien\\ConklinCentralSnapshot_1.ss'), " +
                "(NAME=[DataTwo], FILENAME=N'/var/sql/ConklinCentralSnapshot_2.ss') " +
                "AS SNAPSHOT OF [ConklinCentral]",
            sql.executed.single()
        )
    }

    @Test
    fun createSkipsExistingSnapshot() {
        val sql = SqlServerStub(snapshotExists = true)
        withDatabase(sql) { database ->
            assertFalse(DatabaseSnapshots.createSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot"))
        }
        assertTrue(sql.executed.isEmpty())
    }

    @Test
    fun restoreReturnsDatabaseToMultiUserAfterFailure() {
        val sql = SqlServerStub(snapshotExists = true, failOn = "RESTORE DATABASE")
        withDatabase(sql) { database ->
            assertFailsWith<SQLException> {
                DatabaseSnapshots.restoreSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot")
            }
        }
        assertEquals(
            listOf(
                "ALTER DATABASE [ConklinCentral] SET SINGLE_USER WITH ROLLBACK IMMEDIATE",
                "RESTORE DATABASE [ConklinCentral] FROM DATABASE_SNAPSHOT = N'ConklinCentralSnapshot'",
                "ALTER DATABASE [ConklinCentral] SET MULTI_USER"
            ), sql.executed
        )
    }

    @Test
    fun restoreAndDeleteUseTheRequestedSnapshot() {
        val sql = SqlServerStub(snapshotExists = true)
        withDatabase(sql) { database ->
            DatabaseSnapshots.restoreSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot")
            DatabaseSnapshots.deleteSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot")
        }
        assertEquals(
            listOf(
                "ALTER DATABASE [ConklinCentral] SET SINGLE_USER WITH ROLLBACK IMMEDIATE",
                "RESTORE DATABASE [ConklinCentral] FROM DATABASE_SNAPSHOT = N'ConklinCentralSnapshot'",
                "ALTER DATABASE [ConklinCentral] SET MULTI_USER",
                "DROP DATABASE [ConklinCentralSnapshot]"
            ), sql.executed
        )
    }

    @Test
    fun deleteRefusesMissingOrWrongSourceSnapshot() {
        val sql = SqlServerStub(snapshotExists = false)
        withDatabase(sql) { database ->
            assertFailsWith<IllegalStateException> {
                DatabaseSnapshots.deleteSnapshot(database, "ConklinCentral", "ConklinCentralSnapshot")
            }
        }
        assertTrue(sql.executed.isEmpty())
        assertEquals(listOf("ConklinCentralSnapshot", "ConklinCentral"), sql.snapshotParameters)
    }

    @Test
    fun preflightChecksBothSnapshotsBeforeAnyChanges() {
        val sql = SqlServerStub(snapshotExists = true, missingSnapshot = "SharedDataSnapshot")
        withDatabase(sql) { database ->
            assertFailsWith<IllegalStateException> {
                DatabaseSnapshots.requireSnapshotsExist(database, listOf(
                    "ConklinCentral" to "ConklinCentralSnapshot",
                    "SharedData" to "SharedDataSnapshot"
                ))
            }
        }
        assertTrue(sql.executed.isEmpty())
        assertEquals(
            listOf("ConklinCentralSnapshot", "ConklinCentral", "SharedDataSnapshot", "SharedData"),
            sql.snapshotParameters
        )
    }

    @Test
    fun sharedDataOperationsUseItsOwnSnapshot() {
        val sql = SqlServerStub(snapshotExists = true)
        withDatabase(sql) { database ->
            DatabaseSnapshots.restoreSnapshot(database, "SharedData", "SharedDataSnapshot")
            DatabaseSnapshots.deleteSnapshot(database, "SharedData", "SharedDataSnapshot")
        }
        assertEquals(
            listOf(
                "ALTER DATABASE [SharedData] SET SINGLE_USER WITH ROLLBACK IMMEDIATE",
                "RESTORE DATABASE [SharedData] FROM DATABASE_SNAPSHOT = N'SharedDataSnapshot'",
                "ALTER DATABASE [SharedData] SET MULTI_USER",
                "DROP DATABASE [SharedDataSnapshot]"
            ), sql.executed
        )
    }

    private fun withDatabase(sql: SqlServerStub, block: (Database) -> Unit) {
        val previousDefault = TransactionManager.defaultDatabase
        val database = Database.connect(getNewConnection = { sql.connection() })
        try {
            block(database)
        } finally {
            TransactionManager.closeAndUnregister(database)
            TransactionManager.defaultDatabase = previousDefault
        }
    }

    private class SqlServerStub(
        private val snapshotExists: Boolean,
        private val files: List<List<Any>> = emptyList(),
        private val failOn: String? = null,
        private val missingSnapshot: String? = null
    ) {
        var catalog: String? = null
        var autoCommit = false
        val executed = mutableListOf<String>()
        val snapshotParameters = mutableListOf<String>()

        fun connection(): Connection = proxy(Connection::class.java) { name, args ->
            when (name) {
                "setCatalog" -> { catalog = args[0] as String; null }
                "setAutoCommit" -> { autoCommit = args[0] as Boolean; null }
                "createStatement" -> proxy(Statement::class.java) { method, values ->
                    if (method == "execute") {
                        val sql = values[0] as String
                        executed.add(sql)
                        if (failOn != null && sql.startsWith(failOn)) throw SQLException("Simulated failure")
                        true
                    } else null
                }
                "prepareStatement" -> {
                    val query = args[0] as String
                    val parameters = mutableMapOf<Int, String>()
                    proxy(PreparedStatement::class.java) { method, values ->
                        when (method) {
                            "setString" -> {
                                parameters[values[0] as Int] = values[1] as String
                                if (query.contains("sys.databases")) snapshotParameters.add(values[1] as String)
                                null
                            }
                            "executeQuery" -> resultSet(
                                if (query.contains("sys.databases")) {
                                    listOf(listOf(if (snapshotExists && parameters[1] != missingSnapshot) 1 else 0))
                                } else files
                            )
                            else -> null
                        }
                    }
                }
                else -> null
            }
        }

        private fun resultSet(rows: List<List<Any>>): ResultSet {
            var index = -1
            return proxy(ResultSet::class.java) { name, args ->
                when (name) {
                    "next" -> ++index < rows.size
                    "getInt" -> rows[index][(args[0] as Int) - 1] as Int
                    "getString" -> rows[index][(args[0] as Int) - 1] as String
                    else -> null
                }
            }
        }

        private fun <T> proxy(type: Class<T>, handler: (String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                handler(method.name, args ?: emptyArray()) ?: when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            })
    }
}
