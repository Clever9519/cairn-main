package com.cairnlabs.core.files

/**
 * What became of the originals the owner asked to delete after adding files
 * (P16.5, spec §6.3). [notDeleted] names, through [displayName], the ones the
 * provider would not or could not delete, so the owner can delete them in
 * their file app.
 */
data class OriginalsResult(val deleted: Int, val notDeleted: List<String>)
