package com.parinherm.entity.utilities

import org.jetbrains.exposed.sql.Database
import java.sql.Connection

object DatabaseSnapshots {
    fun requireSnapshotsExist(database: Database, snapshots: List<Pair<String, String>>) = withMaster(database) { connection ->
        snapshots.forEach { (dbName, snapshotName) ->
            validateNames(dbName, snapshotName)
            check(snapshotExists(connection, dbName, snapshotName)) { "Snapshot $snapshotName for $dbName was not found" }
        }
    }

    fun createSnapshot(database: Database, dbName: String, snapshotName: String): Boolean =
        withMaster(database) { connection ->
            validateNames(dbName, snapshotName)
            if (snapshotExists(connection, dbName, snapshotName)) return@withMaster false

            val files = connection.prepareStatement(
                "SELECT file_id, name, physical_name FROM sys.master_files " +
                    "WHERE database_id = DB_ID(?) AND type_desc = 'ROWS' ORDER BY file_id"
            ).use { statement ->
                statement.queryTimeout = 600
                statement.setString(1, dbName)
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            val physicalName = rows.getString(3)
                            val separator = maxOf(physicalName.lastIndexOf('/'), physicalName.lastIndexOf('\\'))
                            check(separator >= 0) { "Cannot determine the data directory for $physicalName" }
                            add(Triple(rows.getInt(1), rows.getString(2), physicalName.substring(0, separator + 1)))
                        }
                    }
                }
            }
            check(files.isNotEmpty()) { "No data files found for database $dbName" }
            val definitions = files.joinToString(", ") { (id, name, directory) ->
                val filename = directory + snapshotName + (if (files.size > 1) "_$id" else "") + ".ss"
                "(NAME=${identifier(name)}, FILENAME=${literal(filename)})"
            }
            execute(connection, "CREATE DATABASE ${identifier(snapshotName)} ON $definitions AS SNAPSHOT OF ${identifier(dbName)}")
            true
        }

    fun deleteSnapshot(database: Database, dbName: String, snapshotName: String) = withMaster(database) { connection ->
        validateNames(dbName, snapshotName)
        check(snapshotExists(connection, dbName, snapshotName)) { "Snapshot $snapshotName for $dbName was not found" }
        execute(connection, "DROP DATABASE ${identifier(snapshotName)}")
    }

    fun restoreSnapshot(database: Database, dbName: String, snapshotName: String) = withMaster(database) { connection ->
        validateNames(dbName, snapshotName)
        check(snapshotExists(connection, dbName, snapshotName)) { "Snapshot $snapshotName for $dbName was not found" }
        var singleUser = false
        var failure: Exception? = null
        try {
            execute(connection, "ALTER DATABASE ${identifier(dbName)} SET SINGLE_USER WITH ROLLBACK IMMEDIATE")
            singleUser = true
            execute(connection, "RESTORE DATABASE ${identifier(dbName)} FROM DATABASE_SNAPSHOT = ${literal(snapshotName)}")
        } catch (e: Exception) {
            failure = e
            throw e
        } finally {
            if (singleUser) {
                try {
                    execute(connection, "ALTER DATABASE ${identifier(dbName)} SET MULTI_USER")
                } catch (e: Exception) {
                    if (failure != null) failure.addSuppressed(e) else throw e
                }
            }
        }
    }

    private fun snapshotExists(connection: Connection, dbName: String, snapshotName: String): Boolean =
        connection.prepareStatement(
            "SELECT COUNT(*) FROM sys.databases WHERE name = ? AND source_database_id = DB_ID(?)"
        ).use { statement ->
            statement.queryTimeout = 600
            statement.setString(1, snapshotName)
            statement.setString(2, dbName)
            statement.executeQuery().use { rows -> rows.next() && rows.getInt(1) > 0 }
        }

    private fun execute(connection: Connection, sql: String) {
        connection.createStatement().use { statement ->
            statement.queryTimeout = 600
            statement.execute(sql)
        }
    }

    private fun <T> withMaster(database: Database, block: (Connection) -> T): T {
        val exposedConnection = database.connector()
        try {
            val connection = exposedConnection.connection as? Connection
                ?: error("Database does not use a JDBC connection")
            connection.autoCommit = true
            connection.catalog = "master"
            return block(connection)
        } finally {
            exposedConnection.close()
        }
    }

    private fun validateNames(dbName: String, snapshotName: String) {
        require(dbName.isNotBlank() && dbName.length <= 128) { "Invalid database name" }
        require(snapshotName.isNotBlank() && snapshotName.length <= 128 &&
            snapshotName.none { it in "\\/:*?\"<>|" || it.code < 32 }
        ) { "Invalid snapshot name" }
    }

    private fun identifier(value: String) = "[${value.replace("]", "]]")}]"
    private fun literal(value: String) = "N'${value.replace("'", "''")}'"
}
