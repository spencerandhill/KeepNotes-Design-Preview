package com.keepnc.ui.editor

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.keepnc.R
import com.keepnc.databinding.DialogEditorActionsBinding
import dagger.hilt.android.AndroidEntryPoint

/**
 * BottomSheet dialog for editor overflow actions:
 * 1. "Show checkboxes" / "Hide checkboxes" (Convert note to checklist and back)
 * 2. "Category" (Open category picker)
 * 3. "Delete note" (Confirm and delete note)
 */
@AndroidEntryPoint
class EditorActionsBottomSheet : BottomSheetDialogFragment() {

    private var _binding: DialogEditorActionsBinding? = null
    private val binding get() = _binding!!

    var onPreviewClickListener: (() -> Unit)? = null
    var onToggleCheckboxesListener: (() -> Unit)? = null
    var onEditAsMarkdownClickListener: (() -> Unit)? = null
    var onUncheckAllClickListener: (() -> Unit)? = null
    var onDeleteCheckedClickListener: (() -> Unit)? = null
    var onCategoryClickListener: (() -> Unit)? = null
    var onDuplicateClickListener: (() -> Unit)? = null
    var onShareInNextcloudClickListener: (() -> Unit)? = null
    var onDeleteClickListener: (() -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogEditorActionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val isChecklistMode = arguments?.getBoolean(ARG_IS_CHECKLIST_MODE) ?: false
        val isFullChecklist = arguments?.getBoolean(ARG_IS_FULL_CHECKLIST) ?: false
        val hasCheckedItems = arguments?.getBoolean(ARG_HAS_CHECKED_ITEMS) ?: false
        val canDuplicate = arguments?.getBoolean(ARG_CAN_DUPLICATE) ?: true
        val showShareInNextcloud = arguments?.getBoolean(ARG_SHOW_SHARE_IN_NEXTCLOUD) ?: false

        binding.tvToggleCheckboxes.text = getString(
            when {
                isChecklistMode -> R.string.editor_action_hide_checkboxes
                isFullChecklist -> R.string.editor_action_open_as_list
                else -> R.string.editor_action_show_checkboxes
            }
        )

        binding.actionPreview.visibility = if (arguments?.getBoolean(ARG_SHOW_PREVIEW) == true) View.VISIBLE else View.GONE
        binding.actionPreview.setOnClickListener {
            dismiss()
            onPreviewClickListener?.invoke()
        }

        binding.actionEditMarkdown.visibility = if (isChecklistMode) View.VISIBLE else View.GONE
        binding.actionUncheckAll.visibility =
            if (isChecklistMode && hasCheckedItems) View.VISIBLE else View.GONE
        binding.actionDeleteChecked.visibility =
            if (isChecklistMode && hasCheckedItems) View.VISIBLE else View.GONE
        binding.actionDuplicate.visibility =
            if (canDuplicate) View.VISIBLE else View.GONE
        binding.actionShareNextcloud.visibility =
            if (showShareInNextcloud) View.VISIBLE else View.GONE

        binding.actionToggleCheckboxes.setOnClickListener {
            dismiss()
            onToggleCheckboxesListener?.invoke()
        }

        binding.actionEditMarkdown.setOnClickListener {
            dismiss()
            onEditAsMarkdownClickListener?.invoke()
        }

        binding.actionUncheckAll.setOnClickListener {
            dismiss()
            onUncheckAllClickListener?.invoke()
        }

        binding.actionDeleteChecked.setOnClickListener {
            dismiss()
            onDeleteCheckedClickListener?.invoke()
        }

        binding.actionCategory.setOnClickListener {
            dismiss()
            onCategoryClickListener?.invoke()
        }

        binding.actionDuplicate.setOnClickListener {
            dismiss()
            onDuplicateClickListener?.invoke()
        }

        binding.actionShareNextcloud.setOnClickListener {
            dismiss()
            onShareInNextcloudClickListener?.invoke()
        }

        binding.actionDelete.setOnClickListener {
            dismiss()
            onDeleteClickListener?.invoke()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "EditorActionsBottomSheet"
        private const val ARG_IS_CHECKLIST_MODE = "is_checklist_mode"
        private const val ARG_IS_FULL_CHECKLIST = "is_full_checklist"
        private const val ARG_HAS_CHECKED_ITEMS = "has_checked_items"
        private const val ARG_SHOW_PREVIEW = "show_preview"
        private const val ARG_CAN_DUPLICATE = "can_duplicate"
        private const val ARG_SHOW_SHARE_IN_NEXTCLOUD = "show_share_in_nextcloud"

        fun newInstance(
            isChecklistMode: Boolean,
            isFullChecklist: Boolean,
            hasCheckedItems: Boolean,
            canDuplicate: Boolean = true,
            showShareInNextcloud: Boolean = false,
            showPreview: Boolean = false
        ): EditorActionsBottomSheet {
            return EditorActionsBottomSheet().apply {
                arguments = bundleOf(
                    ARG_IS_CHECKLIST_MODE to isChecklistMode,
                    ARG_IS_FULL_CHECKLIST to isFullChecklist,
                    ARG_HAS_CHECKED_ITEMS to hasCheckedItems,
                    ARG_CAN_DUPLICATE to canDuplicate,
                    ARG_SHOW_SHARE_IN_NEXTCLOUD to showShareInNextcloud,
                    ARG_SHOW_PREVIEW to showPreview
                )
            }
        }
    }
}
