package com.localagent.data.kb

/** Embeddings as INT8 blobs in Room with brute-force cosine search (fine for a few thousand rows on a phone). */
class VectorStore(private val dao: VectorDao, private val embedder: Embedder) {
    data class Hit(val ownerUid: String, val score: Float)

    suspend fun put(ownerType: String, ownerUid: String, text: String): FloatArray {
        val v = embedder.embed(text)
        putVector(ownerType, ownerUid, v)
        return v
    }

    suspend fun putVector(ownerType: String, ownerUid: String, v: FloatArray) {
        val (bytes, scale) = VectorMath.quantize(v)
        val existing = dao.get(ownerType, ownerUid)
        dao.upsert(VectorEntity(id = existing?.id ?: 0, ownerType = ownerType, ownerUid = ownerUid,
            model = embedder.id, dim = v.size, scale = scale, data = bytes))
    }

    suspend fun remove(ownerType: String, ownerUid: String) = dao.delete(ownerType, ownerUid)

    suspend fun search(ownerType: String, query: String, k: Int = 5, minScore: Float = 0f): List<Hit> =
        searchVector(ownerType, embedder.embed(query), k, minScore)

    suspend fun searchVector(ownerType: String, q: FloatArray, k: Int = 5, minScore: Float = 0f): List<Hit> =
        dao.ofType(ownerType).asSequence()
            .filter { it.dim == q.size && it.model == embedder.id }
            .map { Hit(it.ownerUid, VectorMath.cosineInt8(q, it.data)) }
            .filter { it.score >= minScore }
            .sortedByDescending { it.score }
            .take(k).toList()

    fun embed(text: String) = embedder.embed(text)
}
