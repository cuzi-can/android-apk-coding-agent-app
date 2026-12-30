"""Stand-in for the Messages API: scripted tool calls over SSE, and checks on what the app sends."""
import json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
HTML="""<!doctype html><meta name=viewport content="width=device-width"><title>Tip</title><style>body{font:20px sans-serif;background:#123;color:#fff;padding:40px}button{font-size:24px;padding:16px}</style><h1>Tip calculator</h1><button onclick="n.textContent=+n.textContent+1;localStorage.n=n.textContent">Tap</button> <b id=n>0</b><script src=lib.js></script>"""
prev=None; log=open(sys.argv[1],"a",buffering=1)
def script(msgs):
    # Number of assistant turns since the last typed user message decides the step.
    typed=[i for i,m in enumerate(msgs) if m["role"]=="user" and isinstance(m["content"],str)]
    last=msgs[typed[-1]]["content"]; step=sum(m["role"]=="assistant" for m in msgs[typed[-1]:])
    T=lambda n,**i:("tool",n,i)
    if "tip" in last.lower():
        return [[("think","I'll check the folder, then build it."),T("list_dir")],[T("write_file",path="tip/index.html",content=HTML),T("write_file",path="tip/lib.js",content="document.title='ok';")],[T("run_shell",command="ls tip; uname -m; echo $HOME; sleep 2; echo late"),T("run_shell",command="seq 1 20000"),T("run_shell",command="toybox df -h /sdcard; ls /nope")],
          [("text","Done. I made a **tip calculator**.\n\n- Open `tip/index.html`\n- Pin it to your home screen\n\n```js\nconst tip = bill * 0.2;\n```")]][step]
    if "badkey" in last.lower(): return "401"
    if "key" in last.lower(): return [[T("read_file",path="/data/data/dev.pocketagent.e2e/shared_prefs/settings.xml")],[("text","Blocked, as expected.")]][step]
    if "slow" in last.lower(): return [[T("run_shell",command="(sleep 121 &) ; sleep 120",timeout_seconds=200)],[("text","never")]][step]
    if "refuse" in last.lower(): return "refusal"
    return [("text","You said: "+last)]
class H(BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def do_POST(self):
        global prev
        r=json.loads(self.rfile.read(int(self.headers["content-length"])))
        body=json.dumps
        same = prev is None or (r["system"]==prev["system"] and body(r["tools"])==body(prev["tools"]) and body(r["messages"][:len(prev["messages"])])==body(prev["messages"]))
        res=[b for m in r["messages"][-1:] if isinstance(m["content"],list) for b in m["content"]]
        log.write(body({"path":self.path,"key":self.headers.get("authorization"),"beta":self.headers.get_all("anthropic-beta"),"append_only":same,"n":len(r["messages"]),"last":res or r["messages"][-1]["content"],**({"params":{k:v for k,v in r.items() if k not in("messages","system")},"system":r["system"]} if prev is None else {})})+"\n"); prev=r
        s=script(r["messages"])
        if s=="401":
            d=b'{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}'
            self.send_response(401);self.send_header("content-type","application/json");self.send_header("content-length",str(len(d)));self.end_headers();self.wfile.write(d);return
        self.send_response(200);self.send_header("content-type","text/event-stream");self.end_headers()
        def ev(t,**k): self.wfile.write(f"event: {t}\ndata: {json.dumps({'type':t,**k})}\n\n".encode());self.wfile.flush()
        ev("message_start",message={"id":"msg_1","type":"message","role":"assistant","model":r["model"],"content":[],"stop_reason":None,"stop_sequence":None,"usage":{"input_tokens":1200,"output_tokens":1,"cache_read_input_tokens":3000,"cache_creation_input_tokens":0}})
        stop="refusal" if s=="refusal" else "end_turn"
        for i,b in enumerate([] if s=="refusal" else s):
            if b[0]=="tool":
                stop="tool_use"; ev("content_block_start",index=i,content_block={"type":"tool_use","id":f"toolu_{len(r['messages'])}_{i}","name":b[1],"input":{}})
                j=json.dumps(b[2]); parts=[j[k:k+60] for k in range(0,len(j),60)]
                for p in parts: ev("content_block_delta",index=i,delta={"type":"input_json_delta","partial_json":p})
            elif b[0]=="think":
                ev("content_block_start",index=i,content_block={"type":"thinking","thinking":"","signature":""}); ev("content_block_delta",index=i,delta={"type":"thinking_delta","thinking":b[1]}); ev("content_block_delta",index=i,delta={"type":"signature_delta","signature":"c2ln"})
            else:
                ev("content_block_start",index=i,content_block={"type":"text","text":""})
                for k in range(0,len(b[1]),12): ev("content_block_delta",index=i,delta={"type":"text_delta","text":b[1][k:k+12]})
            ev("content_block_stop",index=i)
        ev("message_delta",delta={"stop_reason":stop,"stop_sequence":None,**({"stop_details":{"type":"refusal","category":"cyber","explanation":"Test refusal."}} if stop=="refusal" else {})},usage={"output_tokens":80})
        ev("message_stop")
ThreadingHTTPServer(("127.0.0.1",8765),H).serve_forever()
