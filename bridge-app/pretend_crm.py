"""Pretend CRM for the virtual phone test: same answers as includes/c2cline.php, made-up numbers."""
import http.server, json, re, time, sys
S=dict(flag=1,code='12345678',key='a'*64,wait=None,cur=0,st='',end=False,log=[],n=0,beats=0)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def out(self,c,b,t='application/json'):
        b=b.encode(); self.send_response(c); self.send_header('Content-Type',t); self.send_header('Content-Length',str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        p=self.path.split('?')[0]
        if p.startswith('/flag'): return self.out(200,str(S['flag']),'text/plain')
        if p in('/t/ask','/t/askplus'): S['pre']='+971' if p.endswith('plus') else '0'; S['n']+=1; S['wait']=S['n']; S['end']=False; S['st']='start'; S['flag']+=1; return self.out(200,'asked')
        if p=='/t/end': S['end']=True; return self.out(200,'end sent')
        if p=='/t/see': return self.out(200,json.dumps(dict(st=S['st'],beats=S['beats'],log=S['log'])))
        self.out(404,'')
    def do_POST(self):
        b=json.loads(self.rfile.read(int(self.headers.get('Content-Length',0))) or '{}'); p=self.path.rsplit('/',1)[1]
        if p=='pair':
            if b.get('code')!=S['code']: return self.out(403,json.dumps(dict(message='That code is wrong or has expired.')))
            return self.out(200,json.dumps(dict(key=S['key'],flag='http://10.0.2.2:8099/flag.txt')))
        if self.headers.get('X-BRG-Line')!=S['key']: return self.out(401,'{}')
        if p=='next':
            i,S['wait']=S['wait'],None
            return self.out(200,json.dumps(dict(id=i,one=S['pre']+'500000041',two=S['pre']+'500000042',label='Sample · SR-0001') if i else dict(id=0)))
        S['beats']+=1
        if b.get('id'):
            if b['step']!=S['st']: S['log'].append(f"{b['id']}:{b['step']}:{b.get('info','')}:{b.get('secs')}")
            S['st']=b['step']
        self.out(200,json.dumps(dict(ok=True,end=S['end'] and b.get('step') not in('ended','failed'))))
http.server.ThreadingHTTPServer(('0.0.0.0',8099),H).serve_forever()
