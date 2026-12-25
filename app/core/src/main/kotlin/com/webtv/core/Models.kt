package com.webtv.core

import org.json.JSONObject

data class Folder(val id: String, val name: String)
data class Video(
    val id: String, val folderId: String, val name: String, val relativePath: String,
    val duration: Double?, val height: Int?, val position: Double, val completed: Boolean,
    val watchedAt: Long?,
    val source: String = "library", val sharedBy: String? = null,
) {
    companion object {
        fun fromJson(json: JSONObject) = Video(
            id = json.getString("id"), folderId = json.getString("folderId"),
            name = json.getString("name"), relativePath = json.getString("relativePath"),
            duration = if (json.isNull("duration")) null else json.getDouble("duration"),
            height = if (json.isNull("height")) null else json.getInt("height"),
            position = json.optDouble("position", 0.0),
            completed = json.optInt("completed", 0) != 0,
            watchedAt = if (json.isNull("watchedAt")) null else json.getLong("watchedAt"),
            source = json.optString("source", "library"),
            sharedBy = if (json.isNull("sharedBy")) null else json.getString("sharedBy"),
        )
    }
}
data class Library(val folders: List<Folder>, val videos: List<Video>)
