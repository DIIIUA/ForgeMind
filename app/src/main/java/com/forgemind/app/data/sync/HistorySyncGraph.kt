package com.forgemind.app.data.sync

import com.forgemind.app.agent.tasks.TaskPlanCodec
import com.forgemind.app.agent.team.GroupConversationPolicy
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.data.knowledge.KnowledgePolicy
import com.forgemind.app.data.memory.MemoryPolicy
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.json.Json

internal data class HistorySyncScope(val type:String,val key:String)
internal data class HistorySyncLink(val parent:HistorySyncRecordKey,val required:Boolean=true,
    val owner:String?=null,val scope:HistorySyncScope?=null,val role:String?=null)
internal data class HistorySyncNode(val key:HistorySyncRecordKey,val owner:String?=null,
    val scope:HistorySyncScope?=null,val role:String?=null,val links:List<HistorySyncLink> = emptyList(),
    val treeParent:HistorySyncRecordKey?=null)
internal data class HistorySyncGraphIssue(val reason:HistorySyncConflictReason,val keys:Set<HistorySyncRecordKey>)
class HistorySyncGraphInvalid:IllegalArgumentException("Related history records are inconsistent; no history was replaced")

/** Compact relational metadata only. Bodies remain in the disk-backed snapshot.
 * Missing historical branch parents, worker links and usage references are legal; a present
 * message reference must still point into its own chat. Local/global memory scopes never merge.
 */
class HistorySyncGraph private constructor(internal val nodes:Map<HistorySyncRecordKey,HistorySyncNode>) {
    fun requireValid(cancelled:()->Unit={}) {
        if(HistorySyncGraphConstraints.issues(nodes.mapValues{listOf(it.value)},cancelled).isNotEmpty())throw HistorySyncGraphInvalid()
    }
    companion object {
        fun capture(records:ArchiveRecords,cancelled:()->Unit={}):HistorySyncGraph {
            val nodes=linkedMapOf<HistorySyncRecordKey,HistorySyncNode>()
            fun key(kind:String,id:String)=HistorySyncRecordKey(kind,id).also{it.validate()}
            fun historicalKey(kind:String,id:String)=runCatching{key(kind,id)}.getOrNull()
            fun add(kind:String,id:String,owner:String?=null,scope:HistorySyncScope?=null,role:String?=null,
                links:List<HistorySyncLink> = emptyList(),parent:HistorySyncRecordKey?=null) {
                cancelled();val idKey=key(kind,id);check(idKey !in nodes)
                nodes[idKey]=HistorySyncNode(idKey,owner,scope,role,links.distinct(),parent)
            }
            fun link(kind:String,id:String,required:Boolean=true,owner:String?=null,
                scope:HistorySyncScope?=null,role:String?=null)=HistorySyncLink(key(kind,id),required,owner,scope,role)
            records.visit(object:ArchiveRecordSink() {
                override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
                    when(kind) {
                        ArchiveKind.Folders->{val row=value as ChatFolderEntity
                            require(FolderHierarchy.validColor(row.colorHex))
                            val parent=row.parentId?.let{key("folders",it)}
                            add(kind.name,row.id,links=parent?.let{listOf(HistorySyncLink(it))}.orEmpty(),parent=parent)}
                        ArchiveKind.Sessions->{val row=value as ChatSessionEntity;TaskPlanCodec.decode(row.agentTaskJson)
                            val links=mutableListOf<HistorySyncLink>()
                            row.folderId?.let{links+=link("folders",it)};row.assistantId?.let{links+=link("assistants",it)}
                            // Old branch cursors can reference a deleted message, but never another chat.
                            runCatching{Json.decodeFromString<Map<String,String>>(row.branchSelectionsJson)}.getOrNull()?.forEach{(parent,child)->
                                historicalKey("messages",parent)?.let{links+=HistorySyncLink(it,false,row.id)}
                                historicalKey("messages",child)?.let{links+=HistorySyncLink(it,false,row.id)}
                            }
                            add(kind.name,row.id,links=links)}
                        ArchiveKind.Messages->{val row=value as ChatMessageEntity
                            val links=mutableListOf(link("sessions",row.sessionId))
                            val parent=row.parentMessageId?.let{historicalKey("messages",it)}
                            parent?.let{links+=HistorySyncLink(it,required=false,owner=row.sessionId)}
                            // Read only recognized application-owned JSON, never user/model prose.
                            ArchiveSelection.record(row)?.let{record->
                                historicalKey("messages",record.parentMessageId)?.let{links+=HistorySyncLink(it,false,record.parentSessionId,role="ASSISTANT")}
                                historicalKey("messages",record.answerMessageId)?.let{links+=HistorySyncLink(it,false,record.childSessionId,role="ASSISTANT")}
                            }
                            if(row.toolName==GroupConversationPolicy.TOOL)runCatching{GroupConversationPolicy.decode(row)}.getOrNull()?.let{group->
                                group.participants.forEach{member->member.seenThroughMessageId?.let{
                                    historicalKey("messages",it)?.let{key->links+=HistorySyncLink(key,false,group.sessionId)}}}
                            }
                            add(kind.name,row.id,row.sessionId,role=row.role,links=links,parent=parent)}
                        ArchiveKind.Checkpoints->{val row=value as CompactionCheckpointEntity
                            add(kind.name,row.id,row.sessionId,links=listOf(link("sessions",row.sessionId)))}
                        ArchiveKind.Assistants->{val row=value as AssistantProfileEntity;add(kind.name,row.id)}
                        ArchiveKind.Notes->{val row=value as MemoryNoteEntity;MemoryPolicy.validateStored(row)
                            val links=mutableListOf<HistorySyncLink>()
                            row.chatId?.let{links+=link("sessions",it)};row.folderId?.let{links+=link("folders",it)}
                            if(row.scopeType=="ASSISTANT")links+=link("assistants",row.scopeKey)
                            add(kind.name,row.id,row.chatId,HistorySyncScope(row.scopeType,row.scopeKey),links=links)}
                        ArchiveKind.Proposals->{val row=value as MemoryProposalEntity
                            require(row.action in setOf("create","update","delete"))
                            val scope=HistorySyncScope(row.scopeType,row.scopeKey)
                            val proposed=MemoryNoteEntity(row.id,row.scopeType,row.scopeKey,
                                chatId=if(row.scopeType=="CHAT")row.scopeKey else null,
                                folderId=if(row.scopeType=="FOLDER")row.scopeKey else null,
                                title=row.title,content=row.content,searchText="")
                            MemoryPolicy.validateStored(proposed)
                            require(row.scopeType!="CHAT" || row.scopeKey==row.sourceSessionId)
                            val links=mutableListOf(link("sessions",row.sourceSessionId))
                            if(row.action=="create")require(row.targetNoteId==null && row.expectedRevision==null)
                            else {require(row.targetNoteId!=null && row.expectedRevision!=null)
                                links+=link("memoryNotes",row.targetNoteId,scope=scope)}
                            if(row.scopeType=="FOLDER")links+=link("folders",row.scopeKey)
                            if(row.scopeType=="ASSISTANT")links+=link("assistants",row.scopeKey)
                            add(kind.name,row.id,row.sourceSessionId,scope,links=links)}
                        ArchiveKind.Schedules->{val row=value as ScheduledPrompt;SchedulePolicy.validate(row)
                            add(kind.name,row.id,row.sessionId,links=listOf(link("sessions",row.sessionId)))}
                        ArchiveKind.Snapshots->{val row=value as FileSnapshotEntity
                            add(kind.name,row.id,row.sessionId,links=listOf(link("sessions",row.sessionId))+
                                listOfNotNull(historicalKey("messages",row.messageId)?.let{HistorySyncLink(it,false,row.sessionId)}))}
                        ArchiveKind.Knowledge->{val row=(value as KnowledgeArchiveDocument).document;KnowledgePolicy.validateDocument(row)
                            val links=mutableListOf<HistorySyncLink>()
                            row.chatId?.let{links+=link("sessions",it)};row.folderId?.let{links+=link("folders",it)}
                            row.assistantId?.let{links+=link("assistants",it)}
                            add(kind.name,row.id,row.chatId,HistorySyncScope(row.scopeType,row.scopeKey),links=links)}
                        // Billing remains historical when a chat/message was deleted; never resurrect it for a log.
                        else->add(kind.name,kind.id(value))
                    }
                }
            })
            return HistorySyncGraph(nodes)
        }
    }
}

/** Shared exact and potential constraints. Each variant is one complete original row, or deletion. */
internal object HistorySyncGraphConstraints {
    fun issues(variants:Map<HistorySyncRecordKey,List<HistorySyncNode?>>,cancelled:()->Unit):List<HistorySyncGraphIssue> {
        val issues=linkedSetOf<HistorySyncGraphIssue>()
        fun issue(reason:HistorySyncConflictReason,keys:Collection<HistorySyncRecordKey>){issues+=HistorySyncGraphIssue(reason,keys.toSet())}
        for((child,versions) in variants)for(node in versions.filterNotNull()) {
            cancelled()
            for(link in node.links)for(parent in variants[link.parent]?:listOf(null)) {
                if(parent==null) {if(link.required)issue(HistorySyncConflictReason.DEPENDENCY,listOf(child,link.parent))}
                else if(link.owner!=null && link.owner!=parent.owner || link.scope!=null && !sameScope(link.scope,parent.scope) ||
                    link.role!=null && link.role!=parent.role)issue(HistorySyncConflictReason.DEPENDENCY,listOf(child,link.parent))
            }
        }
        val scheduled=variants.filter{it.key.kind=="schedules" && it.value.any{node->node!=null}}.keys
        if(scheduled.size>100)issue(HistorySyncConflictReason.CAPACITY,scheduled)
        val edges=linkedMapOf<HistorySyncRecordKey,List<HistorySyncRecordKey>>()
        for((key,versions) in variants)if(key.kind in setOf("folders","messages")) {
            cancelled()
            edges[key]=versions.filterNotNull().mapNotNull{node->node.treeParent?.takeIf{parent->
                parent.kind==key.kind && variants[parent].orEmpty().filterNotNull().any{key.kind=="folders" || it.owner==node.owner}
            }}.distinct()
        }
        // Iterative SCC: long conversations do not recurse or enumerate exponentially many branches.
        data class Frame(val key:HistorySyncRecordKey,var index:Int=0)
        val visited=mutableSetOf<HistorySyncRecordKey>();val order=mutableListOf<HistorySyncRecordKey>()
        for(seed in edges.keys)if(visited.add(seed)) {
            val stack=ArrayDeque<Frame>();stack.add(Frame(seed))
            while(stack.isNotEmpty()) {
                cancelled();val frame=stack.last();val next=edges[frame.key].orEmpty()
                if(frame.index<next.size) {val at=next[frame.index++];if(visited.add(at))stack.add(Frame(at))}
                else{stack.removeLast();order+=frame.key}
            }
        }
        val reverse=mutableMapOf<HistorySyncRecordKey,MutableList<HistorySyncRecordKey>>()
        edges.forEach{(child,parents)->parents.forEach{reverse.getOrPut(it){mutableListOf()}.add(child)}}
        val assigned=mutableSetOf<HistorySyncRecordKey>()
        for(seed in order.asReversed())if(assigned.add(seed)) {
            val component=mutableSetOf<HistorySyncRecordKey>();val stack=ArrayDeque<HistorySyncRecordKey>();stack.add(seed)
            while(stack.isNotEmpty()) {cancelled();val at=stack.removeLast();component+=at
                reverse[at].orEmpty().forEach{if(assigned.add(it))stack.add(it)}}
            if(component.size>1 || edges[seed].orEmpty().contains(seed))issue(HistorySyncConflictReason.HIERARCHY,component)
        }
        // Folder depth is bounded at three; enumerate only those short paths, independently of chat length.
        for(seed in edges.keys.filter{it.kind=="folders"}) {
            val pending=ArrayDeque<List<HistorySyncRecordKey>>();pending.add(listOf(seed))
            while(pending.isNotEmpty()) {cancelled();val path=pending.removeLast()
                for(parent in edges[path.last()].orEmpty())if(parent !in path) {
                    val next=path+parent
                    if(next.size>FolderHierarchy.MAX_DEPTH)issue(HistorySyncConflictReason.HIERARCHY,next)else pending.add(next)
                }
            }
        }
        return issues.toList()
    }
    private fun sameScope(expected:HistorySyncScope,actual:HistorySyncScope?):Boolean = expected==actual ||
        expected.type=="GLOBAL" && actual?.type=="GLOBAL" && expected.key in setOf("",MemoryPolicy.USER_PROFILE_KEY) &&
            actual.key in setOf("",MemoryPolicy.USER_PROFILE_KEY)
}
