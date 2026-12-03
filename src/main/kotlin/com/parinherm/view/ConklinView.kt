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
        val actions = Composite(this, SWT.NONE).apply {
            layout = RowLayout(SWT.HORIZONTAL)
        }
        val logsButton = Button(actions, SWT.PUSH).apply {
            text = "Logs"
            enabled = false
        }
        val messageLogsButton = Button(actions, SWT.PUSH).apply {
            text = "Message Logs"
            enabled = false
        }
        val refreshButton = Button(actions, SWT.CHECK).apply {
            text = "Refresh"
        }
        val status = Label(this, SWT.NONE).apply {
            text = "Select an environment."
            layoutData = GridData(SWT.FILL, SWT.TOP, true, false)
        }
        val logColumns = listOf("Id", "Message", "MessageTemplate", "Level", "TimeStamp", "Exception", "Properties", "LogEvent")
        val messageLogColumns = listOf("Id", "MessageTypeId", "DistributorId", "TimeStamp", "BodyText")
        val logs = Table(this, SWT.BORDER or SWT.FULL_SELECTION or SWT.H_SCROLL or SWT.V_SCROLL).apply {
            headerVisible = true
            linesVisible = true
            layoutData = GridData(SWT.FILL, SWT.FILL, true, true)
            logColumns.forEach { name ->
                TableColumn(this, SWT.NONE).apply {
                    text = name
                    width = if (name == "Id") 70 else 180
                }
            }
        }
        var selectedDb: Database? = null
        var logsActive = false
        var loading = false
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
                        messageLogsButton.enabled = false
                        try {
                            selectedDb = SchemaBuilder.connectConklin(server)
                            logsButton.enabled = true
                            messageLogsButton.enabled = true
                            status.text = "Selected $name ($server)."
                        } catch (e: Exception) {
                            status.text = "Could not select $name: ${e.message}"
                        }
                    }
                }
            }
        }
        fun loadLogs(label: String, query: String, columns: List<String>) {
            val database = selectedDb ?: return
            if (loading) return
            val selectedDate = if (filterEnabled.selection) {
                LocalDate.of(datePicker.year, datePicker.month + 1, datePicker.day)
            } else null
            // SQL Server's datetime2 cannot contain a date after 9999-12-31.
            val endExclusive = selectedDate?.takeIf { it != LocalDate.of(9999, 12, 31) }
                ?.plusDays(1)?.atStartOfDay()
            val display = display
            loading = true
            environmentGroup.enabled = false
            dateFilter.enabled = false
            logsButton.enabled = false
            messageLogsButton.enabled = false
            if (logs.columns.map { it.text } != columns) {
                logs.removeAll()
                logs.columns.forEach { it.dispose() }
                columns.forEach { name ->
                    TableColumn(logs, SWT.NONE).apply {
                        text = name
                        width = if (name == "Id") 70 else 180
                    }
                }
            }
            status.text = "Loading $label..."
            thread(isDaemon = true, name = "conklin-logs") {
                val result = runCatching {
                    transaction(database) {
                        repetitionAttempts = 1
                        val where = if (endExclusive != null) " where [TimeStamp] < ?" else ""
                        val args = endExclusive?.let { listOf(JavaLocalDateTimeColumnType() to it) } ?: emptyList()
                        exec("$query$where order by Id desc", args) { rs ->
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
                            logs.removeAll()
                            rows.forEach { row -> TableItem(logs, SWT.NONE).setText(row.toTypedArray()) }
                            status.text = "Loaded ${rows.size} $label entries."
                        }.onFailure { error ->
                            status.text = "Could not load $label: ${error.message}"
                        }
                        environmentGroup.enabled = true
                        dateFilter.enabled = true
                        logsButton.enabled = true
                        messageLogsButton.enabled = true
                        loading = false
                    }
                }
            }
        }
        val display = display
        val refreshTimer = object : Runnable {
            override fun run() {
                if (isDisposed || !refreshButton.selection || !logsActive) return
                if (!loading) loadLogs("logs", "select top 2000 * from dbo.Logs", logColumns)
                display.timerExec(20_000, this)
            }
        }
        fun updateRefreshTimer() {
            display.timerExec(-1, refreshTimer)
            if (refreshButton.selection && logsActive) {
                display.timerExec(20_000, refreshTimer)
            }
        }
        refreshButton.addListener(SWT.Selection) { updateRefreshTimer() }
        addDisposeListener { display.timerExec(-1, refreshTimer) }
        logsButton.addListener(SWT.Selection) {
            logsActive = true
            loadLogs("logs", "select top 2000 * from dbo.Logs", logColumns)
            updateRefreshTimer()
        }
        messageLogsButton.addListener(SWT.Selection) {
            logsActive = false
            updateRefreshTimer()
            loadLogs(
                "message logs",
                "select top 2000 Id, MessageTypeId, DistributorId, [TimeStamp], LEFT(BodyText, 500) as BodyText from dbo.MessageLogs",
                messageLogColumns
            )
        }
    }
}
