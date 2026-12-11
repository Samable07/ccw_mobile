package com.samable.ccw_mobile.ui.customkeys

import android.os.Bundle
import android.view.View
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityCustomKeysBinding
import com.samable.ccw_mobile.modeck.custom.CustomKeyLayout
import com.samable.ccw_mobile.modeck.custom.CustomKeyStore
import com.samable.ccw_mobile.modeck.custom.CustomKeyWork
import com.samable.ccw_mobile.ui.article.ArticleCardPicker
import com.samable.ccw_mobile.ui.article.ArticleCards
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.widget.AppDialog

/**
 * 自定义按键页：按作品列出已配置的按键方案。
 * - 点条目进入编辑页（横屏画布）；
 * - 开关就地启停，关闭后试玩页恢复作品自带的移动端按键；
 * - 「添加作品」搜索任意作品（与文章编辑页同款搜索弹层）新建方案。
 * 入口：「我的 → 我的内容 → 自定义按键」「软件设置 → 模拟 → 自定义按键」。
 */
class CustomKeysActivity : BaseActivity() {

    private lateinit var binding: ActivityCustomKeysBinding
    private lateinit var adapter: CustomKeysAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomKeysBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = CustomKeysAdapter(
            onOpen = { layout ->
                startActivity(
                    CustomKeyEditorActivity.intent(this, layout.workOid, layout.workTitle, layout.workCover)
                )
            },
            onToggle = { layout, enabled ->
                CustomKeyStore.save(this, layout.copy(enabled = enabled))
                reload()
            },
            onDelete = { layout -> confirmDelete(layout) },
        )
        binding.rvCustomKeys.adapter = adapter
        binding.btnBack.setOnClickListener { finish() }
        binding.btnAdd.setOnClickListener { showAddPicker() }
        binding.btnEmptyAdd.setOnClickListener { showAddPicker() }
    }

    override fun onResume() {
        super.onResume()
        // 从编辑页返回后列表要反映最新保存的方案
        reload()
    }

    private fun reload() {
        val list = CustomKeyStore.all(this)
        adapter.submit(list)
        val empty = list.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        // 空状态自带说明，此时隐藏顶部说明避免重复；有列表时再显示
        binding.tvIntro.visibility = if (empty) View.GONE else View.VISIBLE
        // 空状态下「已配置 0 个方案」没有意义，整行隐藏
        binding.sectionRow.visibility = if (empty) View.GONE else View.VISIBLE
        binding.tvSectionCount.text = getString(R.string.custom_keys_count, list.size)
    }

    /** 新建方案：与文章编辑页同款的作品搜索弹层（ArticleCardPicker），选中即进入编辑页 */
    private fun showAddPicker() {
        ArticleCardPicker(this, ArticleCards.WORK) { oid, title, cover ->
            startActivity(CustomKeyEditorActivity.intent(this, oid, title, cover))
        }.show()
    }

    private fun labelOf(work: CustomKeyWork): String =
        work.title.ifBlank { getString(R.string.custom_keys_untitled, work.oid.takeLast(6)) }

    private fun confirmDelete(layout: CustomKeyLayout) {
        AppDialog.Builder(this)
            .title(R.string.custom_keys_delete_title)
            .message(getString(R.string.custom_keys_delete_message, labelOf(CustomKeyWork(layout.workOid, layout.workTitle, layout.workCover))))
            .negative(R.string.cancel)
            .positive(R.string.custom_key_delete) {
                CustomKeyStore.remove(this, layout.workOid)
                reload()
            }
            .show()
    }
}
