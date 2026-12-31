package jp.kitakaze.player

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 終わった部の金額・件数を入れる小さな画面（浮きボタンの「終了」から開く）。
 * 保存すると受け口へ送り、受け口がその日の記録と入金予定のカレンダーまで書き直す。
 */
class ShiftAmountActivity : Activity() {
    companion object {
        const val EXTRA_PART = "part"
        const val EXTRA_DATE = "date"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val part = intent.getStringExtra(EXTRA_PART) ?: run { finish(); return }
        val d = intent.getStringExtra(EXTRA_DATE) ?: ShiftClient.today()
        setFinishOnTouchOutside(false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = GradientDrawable().apply { setColor(0xFF1B2430.toInt()); cornerRadius = dp(16).toFloat() }
        }
        root.addView(TextView(this).apply {
            text = "${part}の部の金額と件数"
            setTextColor(Color.WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD
        })
        val tot = CheckBox(this).apply {
            text = "アプリの今日の合計で入れる（前の部の分を自動で引く）"
            setTextColor(0xFFCFD8DC.toInt()); textSize = 13f
            isChecked = ShiftClient.lastTot(this@ShiftAmountActivity) && part != ShiftClient.PARTS.first()
        }
        root.addView(tot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        fun field(hint: String): EditText = EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE); setHintTextColor(0xFF78909C.toInt()); textSize = 20f
            imeOptions = EditorInfo.IME_ACTION_NEXT
            setSingleLine()
        }
        fun row(label: String, a: EditText, b: EditText) {
            root.addView(TextView(this).apply { text = label; setTextColor(0xFFB0BEC5.toInt()); textSize = 13f },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f))
            line.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f).apply { leftMargin = dp(10) })
            root.addView(line)
        }
        val rY = field("ロケットナウ（円）"); val rN = field("件数")
        val uY = field("Uber（円）"); val uN = field("件数")
        row("ロケットナウ", rY, rN)
        row("Uber", uY, uN)
        uN.imeOptions = EditorInfo.IME_ACTION_DONE

        val note = TextView(this).apply { setTextColor(0xFFFFCC80.toInt()); textSize = 12f }
        root.addView(note)

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val later = Button(this).apply { text = "あとで" }
        val save = Button(this).apply { text = "保存" }
        btns.addView(later); btns.addView(save)
        root.addView(btns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        later.setOnClickListener { finish() }
        fun n(e: EditText) = e.text.toString().replace(",", "").trim().toIntOrNull() ?: 0
        val doSave = {
            val r = n(rY); val u = n(uY)
            if (r <= 0 && u <= 0) note.text = "ロケットナウかUberの金額を入れてください"
            else {
                ShiftClient.amount(this, part, d, r, n(rN), u, n(uN), tot.isChecked)
                Toast.makeText(this, "${part}の部の金額を送りました。記録と入金予定も更新されます", Toast.LENGTH_LONG).show()
                finish()
            }
        }
        save.setOnClickListener { doSave() }
        uN.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { doSave(); true } else false }

        setContentView(root, ViewGroup.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT))
        window.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        rY.requestFocus()
    }
}
