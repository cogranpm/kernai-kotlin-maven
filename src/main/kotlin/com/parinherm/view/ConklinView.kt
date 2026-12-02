package com.parinherm.view


import com.parinherm.entity.schema.SchemaBuilder
import org.eclipse.swt.SWT
import org.eclipse.swt.layout.GridData
import org.eclipse.swt.layout.GridLayout
import org.eclipse.swt.layout.RowLayout
import org.eclipse.swt.widgets.Button
import org.eclipse.swt.widgets.Composite
import org.eclipse.swt.widgets.DateTime
import org.eclipse.swt.widgets.Group
import org.eclipse.swt.widgets.Label
import org.eclipse.swt.widgets.Table
import org.eclipse.swt.widgets.TableColumn
import org.eclipse.swt.widgets.TableItem
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.javatime.JavaLocalDateTimeColumnType
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.LocalDate
import kotlin.concurrent.thread


class ConklinView(parent: Composite) : Composite(parent, SWT.NONE) {


    init {
        parent.layout = GridLayout(GridData.FILL_BOTH, false)
        layout = GridLayout(1, false)

        val environmentGroup = Group(this, SWT.NONE).apply {
            text = "Environment"
            layout = RowLayout(SWT.HORIZONTAL)
            layoutData = GridData(SWT.FILL, SWT.TOP, true, false)
        }
        val dateFilter = Composite(this, SWT.NONE).apply {
            layout = RowLayout(SWT.HORIZONTAL)
        }
        val filterEnabled = Button(dateFilter, SWT.CHECK).apply {
            text = "On or before"
        }
        val datePicker = DateTime(dateFilter, SWT.DATE or SWT.DROP_DOWN).apply {
            enabled = false
        }
        filterEnabled.addListener(SWT.Selection) {
            datePicker.enabled = filterEnabled.selection
        }
        val logsButton = Button(this, SWT.PUSH).apply {
            text = "Logs"
            enabled = false
        }
        val status = Label(this, SWT.NONE).apply {
            text = "Select an environment."
            layoutData = GridData(SWT.FILL, SWT.TOP, true, false)
        }
        val columns = listOf("Id", "Message", "MessageTemplate", "Level", "TimeStamp", "Exception", "Properties", "LogEvent")
        val logs = Table(this, SWT.BORDER or SWT.FULL_SELECTION or SWT.H_SCROLL or SWT.V_SCROLL).apply {
            headerVisible = true
            linesVisible = true
            layoutData = GridData(SWT.FILL, SWT.FILL, true, true)
            columns.forEach { name ->
                TableColumn(this, SWT.NONE).apply {
                    text = name
                    width = if (name == "Id") 70 else 180
                }
            }
        }
        var selectedDb: Database? = null
        listOf(
            "local" to ".\\sqlexpress",
            "localTest" to ".\\localtest",
            "Dev" to "servervm-wdevp.conklin.com",
            "Test" to "svm-wtestp.conklin.com",
            "Production" to "SqlProduction.conklin.com"
        ).forEach { (name, server) ->
            Button(environmentGroup, SWT.RADIO).apply {
                text = name
                data = server
                addListener(SWT.Selection) {
                    if (selection) {
                        logs.removeAll()
                        selectedDb = null
                        logsButton.enabled = false
                        try {
                            selectedDb = SchemaBuilder.connectConklin(server)
                            logsButton.enabled = true
                            status.text = "Selected $name ($server)."
                        } catch (e: Exception) {
                            status.text = "Could not select $name: ${e.message}"
                        }
                    }
                }
            }
        }
        logsButton.addListener(SWT.Selection) {
            val database = selectedDb ?: return@addListener
            val selectedDate = if (filterEnabled.selection) {
                LocalDate.of(datePicker.year, datePicker.month + 1, datePicker.day)
            } else null
            // SQL Server's datetime2 cannot contain a date after 9999-12-31.
            val endExclusive = selectedDate?.takeIf { it != LocalDate.of(9999, 12, 31) }
                ?.plusDays(1)?.atStartOfDay()
            val display = display
            environmentGroup.enabled = false
            dateFilter.enabled = false
            logsButton.enabled = false
            logs.removeAll()
            status.text = "Loading logs..."
            thread(isDaemon = true, name = "conklin-logs") {
                val result = runCatching {
                    transaction(database) {
                        repetitionAttempts = 1
                        val where = if (endExclusive != null) " where [TimeStamp] < ?" else ""
                        val args = endExclusive?.let { listOf(JavaLocalDateTimeColumnType() to it) } ?: emptyList()
                        exec("select top 2000 * from dbo.Logs$where order by Id desc", args) { rs ->
                            buildList {
                                while (rs.next()) {
                                    add(columns.indices.map { rs.getString(it + 1) ?: "" })
                                }
                            }
                        } ?: emptyList()
                    }
                }
                if (!display.isDisposed) display.asyncExec {
                    if (!isDisposed) {
                        result.onSuccess { rows ->
                            rows.forEach { row -> TableItem(logs, SWT.NONE).setText(row.toTypedArray()) }
                            status.text = "Loaded ${rows.size} log entries."
                        }.onFailure { error ->
                            status.text = "Could not load logs: ${error.message}"
                        }
                        environmentGroup.enabled = true
                        dateFilter.enabled = true
                        logsButton.enabled = true
                    }
                }
            }
        }
    }
}
