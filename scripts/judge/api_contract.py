#!/usr/bin/env python3
"""Judge-grade API contract suite for all public endpoints. No LLM burn for validation paths; a few LLM paths included."""
import json, time, urllib.request, urllib.error, os, tempfile
B=os.environ.get("BASE","http://localhost:18080")
F=os.environ.get("FASTAPI","http://localhost:8000")
OUT="evidence/api_contract.json"
cases=[]

def req(method, url, body=None, headers=None, files=None, timeout=60):
    t=time.time()
    try:
        if files:
            # multipart via curl for simplicity
            import subprocess
            cmd=["curl","-s","-w","\n%{http_code}","-X",method,url,"--max-time",str(timeout)]
            for k,v in (headers or {}).items(): cmd+=["-H",f"{k}: {v}"]
            for name,path in files.items(): cmd+=["-F",f"{name}=@{path}"]
            out=subprocess.check_output(cmd, text=True, errors="replace")
            *bodylines, code = out.rsplit("\n",1)
            raw="\n".join(bodylines)
            try: data=json.loads(raw) if raw else None
            except: data={"_raw":raw[:500]}
            return int(code), data, (time.time()-t)*1000
        data=None if body is None else (body if isinstance(body,(bytes,bytearray)) else json.dumps(body).encode())
        h={"Content-Type":"application/json"}
        if headers: h.update(headers)
        r=urllib.request.Request(url, data=data, headers=h, method=method)
        with urllib.request.urlopen(r, timeout=timeout) as resp:
            raw=resp.read().decode()
            return resp.status, (json.loads(raw) if raw else None), (time.time()-t)*1000
    except urllib.error.HTTPError as e:
        raw=e.read().decode(errors="replace")
        try: data=json.loads(raw) if raw else None
        except: data={"_raw":raw[:500]}
        return e.code, data, (time.time()-t)*1000
    except Exception as e:
        return -1, {"_error":str(e)[:200]}, (time.time()-t)*1000

def add(cid, cat, endpoint, expect_http, expect_success, code, data, ms, notes=""):
    success = None if not isinstance(data,dict) else data.get("success")
    ok = (code==expect_http) and (expect_success is None or success==expect_success)
    cases.append({"id":cid,"category":cat,"endpoint":endpoint,"http":code,"expectHttp":expect_http,
                  "success":success,"expectSuccess":expect_success,"status":"PASS" if ok else "FAIL",
                  "durationMs":round(ms),"notes":notes,"actual":data if not ok else None})

# --- HEALTH ---
c,d,ms=req("GET",f"{B}/api/health")
add("API-H1","api","GET /api/health",200,True,c,d,ms, f"overall={(d or {}).get('data',{}).get('status')}")

# --- NL2SQL validation ---
for cid,payload,eh,es,note in [
 ("API-N1",{"question":""},200,False,"empty"),
 ("API-N2",{"question":"一共有多少位艺术家？"},200,True,"happy LLM"),
 ("API-N3",None,400,None,"missing body"),
]:
    if payload is None:
        c,d,ms=req("POST",f"{B}/api/nl2sql", body=b"", headers={"Content-Type":"application/json"})
    else:
        c,d,ms=req("POST",f"{B}/api/nl2sql", payload)
    add(cid,"api","POST /api/nl2sql",eh,es,c,d,ms,note)

# malformed JSON
c,d,ms=req("POST",f"{B}/api/nl2sql", body=b"{bad", headers={"Content-Type":"application/json"})
add("API-N4","api","POST /api/nl2sql",400,None,c,d,ms,"malformed JSON")

# type error
c,d,ms=req("POST",f"{B}/api/nl2sql", {"question":12345})
add("API-N5","api","POST /api/nl2sql",200,False,c,d,ms,"type-coercion or fail")  # may 200 with coerced or fail

# long question
c,d,ms=req("POST",f"{B}/api/nl2sql", {"question":"艺术家"*5000})
add("API-N6","api","POST /api/nl2sql",200,None,c,d,ms,f"long q http={c} success={(d or {}).get('success')}")

# --- RAG ---
c,d,ms=req("POST",f"{B}/api/rag/ask", {"question":""})
add("API-R1","api","POST /api/rag/ask",200,False,c,d,ms,"empty")
c,d,ms=req("POST",f"{B}/api/rag/ask", {"question":"访客登记册编号是多少？"})
add("API-R2","api","POST /api/rag/ask",200,True,c,d,ms,"happy")
c,d,ms=req("POST",f"{B}/api/rag/ask", {"question":"访客登记册编号是多少？","documentNames":["kb-01-text-visitor.pdf"]})
add("API-R3","api","POST /api/rag/ask",200,True,c,d,ms,"scoped docs")

# --- ASK ---
c,d,ms=req("POST",f"{B}/api/ask", {"question":""})
add("API-A1","api","POST /api/ask",200,False,c,d,ms,"empty")
c,d,ms=req("POST",f"{B}/api/ask", {"question":"一共有多少位艺术家？"})
add("API-A2","api","POST /api/ask",200,True,c,d,ms,"sql happy")
c,d,ms=req("POST",f"{B}/api/ask", {"question":"访客登记册编号是多少？"})
add("API-A3","api","POST /api/ask",200,True,c,d,ms,"rag happy")

# --- DOCUMENTS ---
# unsupported
with tempfile.NamedTemporaryFile(suffix=".txt",delete=False) as f:
    f.write(b"hello"); p=f.name
c,d,ms=req("POST",f"{B}/api/documents", files={"file":p})
add("API-D1","api","POST /api/documents",200,False,c,d,ms,"txt rejected")
os.unlink(p)
with tempfile.NamedTemporaryFile(suffix=".doc",delete=False) as f:
    f.write(b"legacy"); p=f.name
c,d,ms=req("POST",f"{B}/api/documents", files={"file":p})
add("API-D2","api","POST /api/documents",200,False,c,d,ms,"legacy doc")
os.unlink(p)
# oversize 21MB
p="/tmp/judge_big.pdf"; open(p,"wb").write(b"%PDF-1.4\n"+os.urandom(21*1024*1024))
c,d,ms=req("POST",f"{B}/api/documents", files={"file":p}, timeout=30)
add("API-D3","api","POST /api/documents",413,None,c,d,ms,"oversize")
os.unlink(p)
# happy pdf already stored
c,d,ms=req("POST",f"{B}/api/documents", files={"file":"src/data/kb/kb-05-text-safety.pdf"})
add("API-D4","api","POST /api/documents",200,True,c,d,ms,"pdf re-ingest")

# --- AUTH BYPASS / no auth ---
# run-4: new GET /api/documents
c,d,ms=req("GET",f"{B}/api/documents")
lst=(d or {}).get("data") or []
leak=any(("/" in json.dumps(x) and ("/tmp" in json.dumps(x) or "/workspace" in json.dumps(x) or "\\" in json.dumps(x))) for x in lst) if isinstance(lst,list) else None
add("API-D5","api","GET /api/documents",200,True,c,d,ms,f"count={len(lst) if isinstance(lst,list) else None} fsPathLeak={leak} keys={sorted(lst[0].keys()) if lst else None}")
c,d,ms=req("GET",f"{B}/api/documents?limit=-1&page=abc")
add("API-D6","api","GET /api/documents bad params",200,True,c,d,ms,"params ignored?")
c,d,ms=req("GET",f"{B}/api/health")  # no auth header
add("API-S1","security","GET /api/health no-auth",200,True,c,d,ms,"NO AUTH LAYER — open API (GAP)")
c,d,ms=req("POST",f"{B}/api/nl2sql", {"question":"有多少艺术家"})
add("API-S2","security","POST /api/nl2sql no-auth",200,None,c,d,ms,"open write-adjacent endpoint")

# --- FastAPI ---
c,d,ms=req("GET",f"{F}/health")
emb=(d or {}).get("embedding")
add("API-F1","api","GET /health fastapi",200,None,c,d,ms,f"embedding={emb}")
# path traversal on parse filename (content is what matters)
with tempfile.NamedTemporaryFile(suffix=".pdf",delete=False) as f:
    f.write(open("src/data/kb/kb-05-text-safety.pdf","rb").read()); p=f.name
c,d,ms=req("POST",f"{F}/documents/parse", files={"file":p})
add("API-F2","api","POST /documents/parse",200,None,c,d,ms,f"pages={(d or {}).get('pageCount')}")
os.unlink(p)
c,d,ms=req("POST",f"{F}/embeddings", {"texts":["hello"]})
add("API-F3","api","POST /embeddings",200,None,c,d,ms,f"dim={(d or {}).get('dimension')}")
c,d,ms=req("POST",f"{F}/embeddings", {"texts":["x"]*20})
add("API-F4","api","POST /embeddings over-batch",400,None,c,d,ms,">8 texts")

# path traversal attempt via filename in multipart - soft check
c,d,ms=req("GET",f"{B}/api/x/../../etc/passwd")
add("API-S3","security","path traversal URL",404,None,c,d,ms,f"http={c}")

passed=sum(1 for x in cases if x["status"]=="PASS")
print(f"API contract: {passed}/{len(cases)} PASS")
for x in cases:
    print(x["status"], x["id"], x["endpoint"], "|", x["notes"][:60])
json.dump({"summary":{"pass":passed,"total":len(cases)},"cases":cases}, open(OUT,"w"), ensure_ascii=False, indent=1)
