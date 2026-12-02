package com.parinherm.view


import org.eclipse.swt.SWT
import org.eclipse.swt.layout.GridData
import org.eclipse.swt.layout.GridLayout
import org.eclipse.swt.layout.RowLayout
import org.eclipse.swt.widgets.Button
import org.eclipse.swt.widgets.Composite
import org.eclipse.swt.widgets.Group
import org.eclipse.swt.widgets.Label


class ConklinView(parent: Composite) : Composite(parent, SWT.NONE) {

    init {
        parent.layout = GridLayout(GridData.FILL_BOTH, false)
        layout = GridLayout(1, false)
        val lblTest: Label = Label(this, SWT.NONE)
        lblTest.text = "I'm here"

        val environmentGroup = Group(this, SWT.NONE).apply {
            text = "Environment"
            layout = RowLayout(SWT.HORIZONTAL)
            layoutData = GridData(SWT.FILL, SWT.TOP, true, false)
        }
        listOf("local", "localTest", "Dev", "Test", "Production").forEach { value ->
            Button(environmentGroup, SWT.RADIO).apply {
                text = value
                data = value
            }
        }
    }


}
