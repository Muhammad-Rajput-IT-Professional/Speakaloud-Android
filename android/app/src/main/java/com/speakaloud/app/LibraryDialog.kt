package com.speakaloud.app

import android.app.Activity
import android.app.AlertDialog
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File

object LibraryDialog {
    fun show(
        activity: Activity, load: () -> List<File>, open: (File) -> Unit,
        delete: (List<File>, (String) -> Unit) -> Unit,
    ) {
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
        var files = load()
        var busy = false
        val status = TextView(activity).apply {
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), 0)
        }
        val list = ListView(activity)
        val empty = TextView(activity).apply {
            text = "Your library is empty. Open a document or save a note to add items."
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(FrameLayout(activity).apply {
                addView(list, FrameLayout.LayoutParams(-1, -1))
                addView(empty, FrameLayout.LayoutParams(-1, -1))
                list.emptyView = empty
            }, LinearLayout.LayoutParams(-1,
                minOf(dp(360), activity.resources.displayMetrics.heightPixels / 2).coerceAtLeast(dp(96))))
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Library").setView(layout)
            .setNeutralButton("Clear library", null).setNegativeButton("Close", null).create()
        lateinit var adapter: BaseAdapter
        fun confirm(selected: List<File>) {
            if (busy || selected.isEmpty()) return
            AlertDialog.Builder(activity)
                .setTitle(if (selected.size == 1) "Remove library item?" else "Clear library?")
                .setMessage(if (selected.size == 1)
                    "Remove \"${selected.single().nameWithoutExtension}\" from Speakaloud's library?\n\nOnly the app's copy is deleted. Original files, voice models and your current note draft are kept."
                    else "Remove all ${selected.size} library items, including imported PDFs and saved notes?\n\nOriginal files, voice models and your current note draft are kept.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ ->
                    busy = true
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
                    status.text = "Removing..."
                    status.visibility = View.VISIBLE
                    delete(selected) { message ->
                        if (!dialog.isShowing) return@delete
                        busy = false
                        files = load()
                        adapter.notifyDataSetChanged()
                        status.text = message
                        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = files.isNotEmpty()
                    }
                }.show()
        }
        adapter = object : BaseAdapter() {
            override fun getCount() = files.size
            override fun getItem(position: Int) = files[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val file = files[position]
                return LinearLayout(activity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56)
                    addView(TextView(activity).apply {
                        text = file.nameWithoutExtension
                        textSize = 16f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Button(activity).apply {
                        text = "X"
                        contentDescription = "Remove ${file.nameWithoutExtension} from library"
                        minWidth = 0
                        minimumWidth = 0
                        setPadding(0, 0, 0, 0)
                        isFocusable = false
                        setOnClickListener { confirm(listOf(file)) }
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                }
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (!busy) { dialog.dismiss(); open(files[position]) }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                isEnabled = files.isNotEmpty()
                setOnClickListener { confirm(files.toList()) }
            }
        }
        dialog.show()
        dialog.window?.setLayout(minOf(activity.resources.displayMetrics.widthPixels - dp(32), dp(860)),
            ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
