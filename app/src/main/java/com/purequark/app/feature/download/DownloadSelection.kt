package com.purequark.app.feature.download

import org.json.JSONObject

/** Validate concrete selections and exclude folders without changing Quark's checkboxes. */
internal object DownloadSelection {
    fun files(payload: JSONObject): List<JSONObject> {
        val data = payload.optJSONArray("data") ?: throw IllegalArgumentException("无法读取所选文件")
        require(data.length() > 0) { "请先选择文件" }
        require(data.length() <= 5000) { "所选项目过多，请分批选择" }
        val seen = hashSetOf<String>()
        val files = mutableListOf<JSONObject>()
        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: throw IllegalArgumentException("所选文件信息无效")
            // Cloud-drive FileModel.toJson uses `file`; native download groups
            // use `is_group`. Do not recurse into either kind of container.
            if (item.opt("file") == false || item.opt("dir") == true || item.opt("is_group") == true) continue
            val fid = item.optString("fid")
            require(fid.isNotBlank() && fid.length <= 512 && seen.add(fid) &&
                    item.optString("file_name").isNotBlank()) { "所选文件信息无效" }
            files += JSONObject(item.toString())
            require(files.size <= 100) { "一次最多转交 100 个文件，请分批选择" }
        }
        require(files.isNotEmpty()) { "请打开文件夹后再选择文件" }
        return files
    }
}
