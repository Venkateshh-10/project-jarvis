package com.jarvis.agent.debug

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Real interactive Android Calculator Activity included strictly in the `debug` source set
 * (never compiled into release APKs). Used to verify genuine UI interaction — tapping real
 * buttons (2, 5, 0, ×, 4, 8, =) and reading the display TextView via Accessibility/UIAutomator.
 */
class CalculatorTestActivity : Activity() {
    private var current = "0"
    private var operand: Long? = null
    private var pendingOp: String? = null
    private var freshInput = true
    private lateinit var display: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(0xFF070B12.toInt())
            setPadding(32, 240, 32, 48)
        }
        display = TextView(this).apply {
            id = android.R.id.text1
            text = current
            textSize = 48f
            setTextColor(0xFF00E5FF.toInt())
            contentDescription = "calc_display"
            setPadding(16, 48, 16, 64)
        }
        root.addView(display)

        val keys = listOf(
            "7", "8", "9", "÷",
            "4", "5", "6", "×",
            "1", "2", "3", "-",
            "C", "0", "=", "+"
        )
        val grid = GridLayout(this).apply {
            columnCount = 4
            rowCount = 4
        }
        for (key in keys) {
            val btn = Button(this).apply {
                text = key
                contentDescription = "calc_btn_$key"
                textSize = 24f
                setOnClickListener { press(key) }
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = 180
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(8, 8, 8, 8)
                }
            }
            grid.addView(btn)
        }
        root.addView(grid)
        setContentView(root)
    }

    private fun press(key: String) {
        when (key) {
            "C" -> {
                current = "0"
                operand = null
                pendingOp = null
                freshInput = true
            }
            "+", "-", "×", "÷" -> {
                operand = current.toLongOrNull() ?: 0L
                pendingOp = key
                freshInput = true
            }
            "=" -> {
                val a = operand
                val b = current.toLongOrNull()
                val op = pendingOp
                if (a != null && b != null && op != null) {
                    current = when (op) {
                        "+" -> (a + b).toString()
                        "-" -> (a - b).toString()
                        "×" -> (a * b).toString()
                        "÷" -> if (b != 0L) (a / b).toString() else "Err"
                        else -> current
                    }
                    operand = null
                    pendingOp = null
                    freshInput = true
                }
            }
            else -> {
                current = if (freshInput || current == "0") key else current + key
                freshInput = false
            }
        }
        display.text = current
    }
}
