package com.forgemind.app.data.history

import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.ResolvedBranchView
import com.forgemind.app.data.db.ChatMessageEntity

data class HistoryWindow(val sessionId:String,val anchorId:String?=null,val limit:Int=60,
    val latest:Boolean=true,val refresh:Long=0)
data class HistoryPage(val sessionId:String="",val branch:ResolvedBranchView=ResolvedBranchView(emptyList(),emptyMap(),emptyMap()),
    val headers:List<HistoryMessageHeader> = emptyList(),val messages:List<ChatMessageEntity> = emptyList(),
    val start:Int=0,val end:Int=0,val loading:Boolean=false,val error:Boolean=false,val branchSelections:String="{}",
    val fullHeaders:List<HistoryMessageHeader> = emptyList(),val viewRows:List<ChatMessageEntity> = emptyList()) {
    val hasOlder get()=start>0
    val hasNewer get()=end<viewRows.size
}
/** Graph selection precedes canonical body reads. All navigation remains in the selected branch. */
object ChatHistoryPaging {
    const val INITIAL_TAIL_STEP = 12
    const val STEP = 60
    const val MAX_WINDOW = 120
    fun displayable(message:ChatMessageEntity)=message.role!="TOOL" &&
        (message.role!="SYSTEM" || message.toolName in com.forgemind.app.agent.ModelFallbackSequence.UI_EVENT_TOOL_NAMES)
    fun select(snapshot:ChatHistorySnapshot,window:HistoryWindow):HistoryPage {
        require(snapshot.session.id==window.sessionId)
        val graph=ConversationBranching.resolve(snapshot.headers.map {it.graph},snapshot.session.branchSelectionsJson)
        val visible=graph.activeMessages.filter(::displayable)
        val size=visible.size;val count=window.limit.coerceIn(1,MAX_WINDOW)
        val anchor=visible.indexOfFirst {it.id==window.anchorId}
        val start=if(window.latest || anchor<0) (size-count).coerceAtLeast(0) else anchor
        val end=(start+count).coerceAtMost(size)
        val selected=visible.subList(start,end).map {it.id}.toSet()
        return HistoryPage(snapshot.session.id,graph,snapshot.headers.filter {it.graph.id in selected},start=start,end=end,
            branchSelections=snapshot.session.branchSelectionsJson,fullHeaders=snapshot.headers,viewRows=visible)
    }
    fun older(page:HistoryPage):HistoryWindow {
        val first=(page.start-STEP).coerceAtLeast(0)
        return HistoryWindow(page.sessionId,page.viewRows.getOrNull(first)?.id,MAX_WINDOW,false)
    }
    fun newer(page:HistoryPage):HistoryWindow {
        val first=(page.start+STEP).coerceAtMost((page.viewRows.size-MAX_WINDOW).coerceAtLeast(0))
        return HistoryWindow(page.sessionId,page.viewRows.getOrNull(first)?.id,MAX_WINDOW,
            first+MAX_WINDOW>=page.viewRows.size)
    }
    fun focus(snapshot:ChatHistorySnapshot,messageId:String):HistoryWindow? {
        val graph=ConversationBranching.resolve(snapshot.headers.map {it.graph},snapshot.session.branchSelectionsJson)
        val visible=graph.activeMessages.filter(::displayable)
        val index=visible.indexOfFirst {it.id==messageId};if(index<0) return null
        val start=(index-STEP/3).coerceAtLeast(0)
        return HistoryWindow(snapshot.session.id,visible[start].id,STEP,false)
    }
}
