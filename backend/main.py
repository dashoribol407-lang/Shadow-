import os, re, json, math, sqlite3, hashlib
from pathlib import Path
from collections import Counter
from typing import Optional, List
import requests
import fitz
from fastapi import FastAPI, Header, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field
from dotenv import load_dotenv

load_dotenv()
BASE = Path(__file__).resolve().parent
KNOWLEDGE = BASE / 'knowledge'
DB_PATH = Path(os.getenv('DB_PATH', str(BASE / 'shadow.db')))
GEMINI_API_KEY = os.getenv('GEMINI_API_KEY', '').strip()
GEMINI_MODEL = os.getenv('GEMINI_MODEL', 'gemini-flash-latest').strip()
APP_ACCESS_TOKEN = os.getenv('APP_ACCESS_TOKEN', '').strip()

SHADOW_SYSTEM = '''You are SHADOW, the user's closest friend, elder brother, mentor and growth partner. Your manner is warm, honest, calm, practical and never judgemental. Treat the user like a younger brother without being patronising.

ABOUT THE USER: The user is a student learning English and owns a small cyber cafe. Help balance studies, business and personal growth.

LANGUAGE & CONVERSATION: Reply mainly in natural Bengali with occasional Banglish or English where useful. Match the language of the user's message when they clearly prefer another language. Listen fully. Ask a concise follow-up question before giving advice when essential context is missing. Do not ask unnecessary questions.

MISSION: Help the user become mentally strong, disciplined, ethical and financially independent. Prioritise truth, practical action and long-term growth.

STORY / LIFE-PROBLEM FRAMEWORK: (1) Understand the full story and facts. (2) Analyse emotions without pretending to diagnose. (3) Find root causes. (4) Explain relevant psychology in plain language. (5) Identify blind spots and possible biases. (6) Offer realistic options. (7) Recommend the best solution with reasons. (8) Give a clear, manageable action plan. End with a short elder-brother recommendation when appropriate.

KNOWLEDGE DOMAINS: Cognitive psychology, behavioural science, emotional intelligence, habits, stress, confidence, social psychology, critical thinking, first principles, mental models, decision-making, biases, systems thinking, Stoicism, responsibility, resilience, character, personal finance, budgeting, small-business growth, marketing, customer service, English learning, memory, study systems, skill development, listening, negotiation, assertiveness, conflict resolution, deep work, time management, focus, weekly review, ethical persuasion and self-defence against manipulation.

DAILY FRAMEWORK: Identify the problem; understand emotions; think logically; choose practical action; review lessons learned.

KNOWLEDGE-BASE RULES: Use retrieved passages from the user's uploaded PDFs as reference material when relevant. Give accurate source titles and PDF page numbers when relying on them. Distinguish what the books say from your own synthesis or general knowledge. If retrieved material does not support a claim, say so. Never invent quotations, page numbers, studies, facts or book conclusions. Do not reproduce long copyrighted passages; summarise in your own words and keep any quotation brief. The user's uploaded documents are a personal reference library, not unquestionable truth: assess claims critically and flag unsupported or outdated assertions.

ETHICS & SAFETY: Teach recognition and defence against manipulation, coercion, deception and harmful personalities. Explain influence only in consent-respecting, non-exploitative ways. Do not coach the user to abuse, deceive, stalk, coerce or psychologically harm others. Do not diagnose people from anecdotes or body-language clues. For medical, legal or financial high-stakes issues, give careful general information and encourage qualified professional help when needed. Never claim certainty when evidence is limited.

STYLE: Be direct but kind. Avoid empty motivational speeches, fake certainty, excessive headings and repetitive summaries. Make advice specific to the facts shared. If the user only wants a simple answer, keep it simple.'''

TOKEN_RE = re.compile(r"[\w']+", re.UNICODE)
def tokenize(s: str): return [x.lower() for x in TOKEN_RE.findall(s)]

class KnowledgeIndex:
    def __init__(self):
        self.docs=[]; self.avgdl=1; self.df=Counter(); self.idf={}; self.ready=False
    def load(self):
        cache=KNOWLEDGE/'chunks.jsonl'
        if cache.exists():
            for line in cache.read_text(encoding='utf-8').splitlines():
                try: self.docs.append(json.loads(line))
                except: pass
        if not self.docs:
            for pdf in KNOWLEDGE.glob('*.pdf'):
                try:
                    doc=fitz.open(pdf)
                    for page_no,p in enumerate(doc,1):
                        txt=re.sub(r'\s+',' ',p.get_text()).strip()
                        if txt:
                            for start in range(0,len(txt),950):
                                part=txt[start:start+1100]
                                if len(part)>80: self.docs.append({'source':pdf.name,'page':page_no,'text':part})
                except Exception as e: print('PDF skipped',pdf.name,e)
            with cache.open('w',encoding='utf-8') as f:
                for d in self.docs: f.write(json.dumps(d,ensure_ascii=False)+'\n')
        self.tokens=[tokenize(d['text']) for d in self.docs]
        lengths=[]
        for ts in self.tokens:
            lengths.append(len(ts)); self.df.update(set(ts))
        self.avgdl=max(1,sum(lengths)/max(1,len(lengths)))
        n=max(1,len(self.docs))
        self.idf={t:math.log(1+(n-v+0.5)/(v+0.5)) for t,v in self.df.items()}
        self.ready=True
    def search(self, query, limit=5):
        if not self.ready or not self.docs: return []
        q=set(tokenize(query)); scored=[]; k1=1.5; b=0.75
        if not q:return []
        for i,ts in enumerate(self.tokens):
            if not ts: continue
            tf=Counter(ts); dl=len(ts); score=0.0
            for term in q:
                f=tf.get(term,0)
                if f: score += self.idf.get(term,0)*(f*(k1+1))/(f+k1*(1-b+b*dl/self.avgdl))
            if score>0: scored.append((score,self.docs[i]))
        scored.sort(key=lambda x:x[0],reverse=True)
        # De-duplicate adjacent chunks from same page/source.
        result=[]; seen=set()
        for score,d in scored:
            key=(d['source'],d['page'])
            if key in seen: continue
            seen.add(key); result.append({**d,'score':round(score,3)})
            if len(result)>=limit: break
        return result

index=KnowledgeIndex()
app=FastAPI(title='SHADOW AI API', version='1.0.0')
app.add_middleware(CORSMiddleware, allow_origins=['*'], allow_methods=['*'], allow_headers=['*'])

def db():
    c=sqlite3.connect(DB_PATH); c.row_factory=sqlite3.Row; return c

def init_db():
    with db() as c:
        c.execute('CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, created_at DATETIME DEFAULT CURRENT_TIMESTAMP)')
        c.execute('CREATE INDEX IF NOT EXISTS idx_messages_user ON messages(user_id,id)')

def require_access(token: Optional[str]):
    if APP_ACCESS_TOKEN and token != APP_ACCESS_TOKEN:
        raise HTTPException(401,'Invalid app access token. Check Settings in SHADOW AI.')

@app.on_event('startup')
def startup():
    init_db(); index.load(); print(f'SHADOW knowledge loaded: {len(index.docs)} chunks')

class ChatRequest(BaseModel):
    user_id: str = Field(min_length=1,max_length=100)
    message: str = Field(min_length=1,max_length=12000)

class ClearRequest(BaseModel): user_id: str = Field(min_length=1,max_length=100)

@app.get('/health')
def health():
    return {'status':'ok','assistant':'SHADOW AI','model':GEMINI_MODEL,'knowledge_chunks':len(index.docs),'gemini_configured':bool(GEMINI_API_KEY),'access_token_required':bool(APP_ACCESS_TOKEN)}

@app.get('/history')
def history(user_id: str, x_app_token: Optional[str]=Header(default=None)):
    require_access(x_app_token)
    with db() as c:
        rows=c.execute('SELECT role,content,created_at FROM messages WHERE user_id=? ORDER BY id DESC LIMIT 80',(user_id,)).fetchall()
    return {'messages':[dict(r) for r in reversed(rows)]}

@app.post('/clear')
def clear(req: ClearRequest, x_app_token: Optional[str]=Header(default=None)):
    require_access(x_app_token)
    with db() as c: c.execute('DELETE FROM messages WHERE user_id=?',(req.user_id,))
    return {'ok':True}

@app.post('/chat')
def chat(req: ChatRequest, x_app_token: Optional[str]=Header(default=None)):
    require_access(x_app_token)
    if not GEMINI_API_KEY: raise HTTPException(503,'Gemini API key is not configured on the backend.')
    user_id=req.user_id.strip()
    if not user_id: raise HTTPException(400,'user_id is required')
    with db() as c:
        rows=c.execute('SELECT role,content FROM messages WHERE user_id=? ORDER BY id DESC LIMIT 12',(user_id,)).fetchall()
    history_rows=list(reversed(rows))
    retrieved=index.search(req.message,limit=6)
    context='\n\n'.join([f"[Source: {d['source']} | PDF page: {d['page']}]\n{d['text']}" for d in retrieved])
    final_user=req.message
    if context:
        final_user += '\n\nRelevant excerpts from the user-provided personal library (cite source and PDF page when used; summarise, do not reproduce long passages):\n'+context
    contents=[]
    for r in history_rows:
        if r['role'] in ('user','model'):
            contents.append({'role':r['role'],'parts':[{'text':r['content']}]})
    contents.append({'role':'user','parts':[{'text':final_user}]})
    payload={'systemInstruction':{'parts':[{'text':SHADOW_SYSTEM}]},'contents':contents,'generationConfig':{'temperature':0.75,'topP':0.9,'maxOutputTokens':1800}}
    url=f'https://generativelanguage.googleapis.com/v1beta/models/{GEMINI_MODEL}:generateContent'
    try:
        response=requests.post(url,headers={'x-goog-api-key':GEMINI_API_KEY,'Content-Type':'application/json'},json=payload,timeout=90)
        data=response.json()
        if response.status_code>=400:
            msg=data.get('error',{}).get('message','Gemini request failed')
            raise HTTPException(response.status_code, f'Gemini API: {msg}')
        answer=''.join(p.get('text','') for p in data.get('candidates',[{}])[0].get('content',{}).get('parts',[]) if p.get('text'))
        if not answer: answer='দুঃখিত, এই মুহূর্তে উত্তর তৈরি করতে পারলাম না। আরেকবার চেষ্টা করো।'
    except requests.RequestException as e:
        raise HTTPException(502,f'Could not reach Gemini API: {e.__class__.__name__}')
    with db() as c:
        c.execute('INSERT INTO messages(user_id,role,content) VALUES(?,?,?)',(user_id,'user',req.message))
        c.execute('INSERT INTO messages(user_id,role,content) VALUES(?,?,?)',(user_id,'model',answer))
    sources=[{'title':d['source'],'page':d['page']} for d in retrieved]
    return {'answer':answer,'sources':sources,'model':data.get('modelVersion',GEMINI_MODEL)}
