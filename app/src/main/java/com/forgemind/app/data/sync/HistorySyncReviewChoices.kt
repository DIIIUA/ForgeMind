package com.forgemind.app.data.sync

/** Temporary UI choices, bound to one authenticated comparison. They never authorize an apply. */
data class HistorySyncReviewChoices(val reviewId:String,val scope:HistorySyncReviewScope,val token:String,
    val history:Map<HistorySyncRecordKey,HistorySyncSide> = emptyMap(),
    val configuration:Map<ConfigurationSyncKey,HistorySyncSide> = emptyMap()) {
    fun validated(review:HistorySyncReview):HistorySyncReviewChoices {
        require(reviewId==review.id && scope==review.scope && token==review.token)
        require(history.keys.all(review.conflicts.map{it.key}.toSet()::contains))
        require(configuration.keys.all(review.configurationConflicts.map{it.key}.toSet()::contains))
        return copy(history=history.toMap(),configuration=configuration.toMap())
    }
    fun complete(review:HistorySyncReview):Boolean {
        validated(review)
        return history.size==review.conflicts.size && configuration.size==review.configurationConflicts.size
    }
    override fun toString()="HistorySyncReviewChoices(history=${history.size}, configuration=${configuration.size}, values=redacted)"
    companion object {
        fun forReview(review:HistorySyncReview,previous:HistorySyncReviewChoices?):HistorySyncReviewChoices {
            if(previous!=null && previous.reviewId==review.id && previous.scope==review.scope && previous.token==review.token)
                return previous.validated(review)
            return HistorySyncReviewChoices(review.id,review.scope,review.token)
        }
    }
}
