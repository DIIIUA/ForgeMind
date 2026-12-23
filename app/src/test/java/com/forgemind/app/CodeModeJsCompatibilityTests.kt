package com.forgemind.app

import com.forgemind.app.agent.codemode.CodeModeSandboxJs
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Executes the actual generated sandbox in V8 with a fake, effect-free bridge. */
class CodeModeJsCompatibilityTests {
    @Test fun `actual JS bridge preserves positional arrays aliases unicode and never retries failed effects`() {
        val node=System.getenv("FORGEMIND_QA_NODE")?.let(::File) ?: File("D:/nodejs/node.exe")
        assumeTrue("Optional host V8 QA requires Node",node.isFile)
        val js=CodeModeSandboxJs.buildSandboxHtml().substringAfter("<script>").substringBefore("</script>")
        val test="""
            const vm=require('node:vm'), assert=require('node:assert');
            const sandbox=${JsonPrimitive(js)};
            const b64=x=>Buffer.from(x,'utf8').toString('base64');
            async function run(code) {
              const calls=[];let result;
              const ctx={TextEncoder,TextDecoder,navigator:{},addEventListener:()=>{},
                atob:x=>Buffer.from(x,'base64').toString('binary'),btoa:x=>Buffer.from(x,'binary').toString('base64')};
              ctx.window=ctx;
              ctx.__fmHost={ready:()=>{},invoke:(id,target,args)=>{
                calls.push({target,args:JSON.parse(Buffer.from(args,'base64').toString('utf8'))});
                const res = target==='tool:missing' ? {ok:false,isError:true,text:'synthetic failure',errorCode:'NOT_FOUND',retryable:false,data:{phase:'tool'}} :
                  target==='tool:file_read' ? {ok:true,text:'1: complete file contents',data:{size_bytes:22}} :
                  target==='tool:file_write' ? {ok:true,text:'saved',data:{path:'x',dry_run:false,sha256:'test'}} :
                  target==='tool:mcp_list_servers' ? {ok:true,text:'legacy descriptive text',data:{servers:[{id:'s',enabled:false,cached_tool_count:270,advertised_tool_count:0}]}} :
                  target==='mcp_call:server-id:structured' ? {ok:true,text:'human summary',data:{server_id:'s',phase:'tool',result:{answer:42}}} :
                  target==='tool:other_metadata' ? {ok:true,text:'visible original output',data:{result:'metadata-only'}} :
                  {ok:true,text:'{"accepted":true}'};
                ctx.__fmResolve(id,b64(JSON.stringify(res)));
              },finish:(_id,_ok,payload)=>{result=JSON.parse(Buffer.from(payload,'base64').toString('utf8'));}};
              vm.runInNewContext(sandbox,ctx);
              await ctx.__fmRunCodeMode('test',b64(code),b64('{"srv":"server-id"}'),b64('{"writeFile":"file_write","file_write":"file_write"}'));
              return {calls,result};
            }
            (async()=>{
              let r=await run('return await writeFile("x", "Привет", {expectedSha256:"absent"});');
              assert.equal(r.result.ok,true);assert.deepEqual(r.calls,[{target:'tool-pos:file_write',args:['x','Привет',{expectedSha256:'absent'}]}]);
              r=await run('return await functions.fileWrite({filePath:"x",text:"v"});');
              assert.equal(r.calls[0].target,'tool:fileWrite');assert.deepEqual(r.calls[0].args,{filePath:'x',text:'v'});
              r=await run('return await tools.batch([{x:1}]);');
              assert.deepEqual(r.calls,[{target:'tool-pos:batch',args:[[{x:1}]]}]);
              r=await run('return await tools.raw.fileWrite("x",false);');
              assert.equal(r.result.ok,true);assert.deepEqual(r.calls[0].args,['x',false]);
              r=await run('return await call("file_write","x","y");');
              assert.equal(r.calls[0].target,'tool-pos:file_write');assert.deepEqual(r.calls[0].args,['x','y']);
              r=await run('return await mcp.srv.makeImage("p",{n:2});');
              assert.equal(r.calls[0].target,'mcp_call_pos:server-id:makeImage');
              r=await run('async () => {await file_write({path:"x",content:"one"});throw new Error("after-effect");}');
              assert.equal(r.result.ok,false);assert.equal(r.calls.length,1);
              r=await run('return typeof JSON.stringify + ":" + typeof Promise.resolve;');
              assert.equal(r.result.value,'function:function');
              r=await run('try {await tools.missing({});}catch(e){return {tool:e.tool,code:e.code,retryable:e.retryable,phase:e.phase};}');
              assert.deepEqual(r.result.value,{tool:'missing',code:'NOT_FOUND',retryable:false,phase:'tool'});
              r=await run('const failed=await tools.raw.missing({});const next=await tools.raw.file_read({path:"x"});return [failed.ok,next.text,next.data.size_bytes];');
              assert.deepEqual(r.result.value,[false,'1: complete file contents',22]);assert.equal(r.calls.length,2);
              r=await run('await tools.file_write({path:"x",content:"one"});await tools.missing({});');
              assert.equal(r.result.ok,false);assert.equal(r.result.partial_results.length,2);assert.equal(r.result.error_details.code,'NOT_FOUND');
              r=await run('return await tools.file_read({path:"x"});');assert.equal(r.result.value,'1: complete file contents');
              r=await run('return await tools.file_write({path:"x",content:"one"});');assert.equal(r.result.value.path,'x');assert.equal(r.result.value.text,'saved');
              r=await run('return await mcp.servers();');assert.equal(Array.isArray(r.result.value),true);assert.equal(r.result.value[0].enabled,false);
              r=await run('await tools.file_read({path:"x"});');assert.equal(r.result.value.source,'automatic_last_call');assert.equal(r.result.value.generated_by_script,false);
              r=await run('return await search({query:"file"});');assert.equal(r.calls[0].args.format,'json');
              r=await run('return await mcp.srv.structured({});');assert.equal(r.result.value.answer,42);
              r=await run('return await tools.other_metadata({});');assert.equal(r.result.value,'visible original output');
              r=await run('const tools = await mcp.tools("srv");return tools;');
              assert.equal(r.result.ok,false);assert.equal(r.calls.length,0);assert.equal(r.result.error_details.code,'RESERVED_BINDING');assert.match(r.result.error,/serverTools/);
              r=await run('const mcp = {};return mcp;');
              assert.equal(r.result.error_details.code,'RESERVED_BINDING');assert.equal(r.calls.length,0);
              r=await run('const serverTools = await mcp.tools("srv");return serverTools;');assert.equal(r.result.ok,true);
              r=await run('await tools.file_write({path:"x",content:"one"});throw new SyntaxError("Identifier \'tools\' has already been declared");');
              assert.equal(r.result.error_details.code,'JAVASCRIPT_ERROR');assert.equal(r.calls.length,1);assert.equal(r.result.partial_results.length,1);assert.doesNotMatch(r.result.error,/No tool call was dispatched/);
              process.stdout.write('V8 bridge cases PASS: 22');
            })().catch(e=>{process.stderr.write(String(e.stack));process.exitCode=1});
        """.trimIndent()
        val folder=Files.createTempDirectory("fm-js-adapters").toFile()
        try {
            val script=File(folder,"test.cjs").apply {writeText(test)}
            val output=File(folder,"output.txt")
            val child=ProcessBuilder(node.absolutePath,script.absolutePath).redirectErrorStream(true).redirectOutput(output).start()
            val done=child.waitFor(15,TimeUnit.SECONDS)
            if(!done) child.destroyForcibly()
            assertTrue("V8 QA timed out",done)
            assertEquals(output.readText(),0,child.exitValue())
            assertTrue(output.readText().contains("cases PASS: 22"))
        } finally {folder.deleteRecursively()}
    }
}
