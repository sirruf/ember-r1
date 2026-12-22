"""99 phrases (ru, en, es) for the offline assistant: how often a small model picks the right action and value.
Run: llama-server -m model.gguf --port 8191 --jinja -c 16384 -np 4; python3 eval.py 8191 tools|json fg|qw
"""
import json,sys,time,urllib.request,re
from concurrent.futures import ThreadPoolExecutor
port,mode=sys.argv[1],sys.argv[2]
# phrase | expected action | expected argument (None = any)
RAW='''
разбуди меня в семь утра|alarm|07:00
поставь будильник на 6:30|alarm|06:30
будильник на восемь пятнадцать|alarm|08:15
подними меня завтра в 5 утра|alarm|05:00
мне надо встать в шесть сорок|alarm|06:40
поставь таймер на 10 минут|timer|10
засеки пять минут|timer|5
таймер на полчаса|timer|30
напомни через 20 минут выключить плиту|timer|20
обратный отсчёт три минуты|timer|3
запиши: купить молоко|note|молоко
сделай заметку позвонить маме|note|маме
запомни код от подъезда 45|note|45
добавь в заметки идею про лампу|note|ламп
надо не забыть забрать посылку, запиши|note|посылк
включи радио|radio|None
поставь какую-нибудь радиостанцию|radio|None
хочу послушать радио|radio|None
выключи музыку|stop|None
останови радио|stop|None
хватит играть|stop|None
сделай погромче|volume|up
тише|volume|down
убавь звук|volume|down
прибавь громкость|volume|up
который час|time|None
сколько времени|time|None
какое сегодня число|time|None
кто написал Войну и мир|server|None
какая завтра погода в Мадриде|server|None
почему небо голубое|server|None
переведи на английский доброе утро|server|None
найди кафе рядом|server|None
wake me up at seven am|alarm|07:00
set an alarm for 6:30|alarm|06:30
alarm at quarter past eight in the morning|alarm|08:15
get me up tomorrow at 5 am|alarm|05:00
I need to be up by six forty|alarm|06:40
set a timer for 10 minutes|timer|10
count down five minutes|timer|5
timer for half an hour|timer|30
remind me in 20 minutes to turn off the stove|timer|20
three minute timer|timer|3
note: buy milk|note|milk
make a note to call mom|note|mom
remember the door code 45|note|45
add my lamp idea to notes|note|lamp
write down pick up the parcel|note|parcel
turn on the radio|radio|None
play some radio station|radio|None
I want to listen to the radio|radio|None
turn off the music|stop|None
stop the radio|stop|None
stop playing|stop|None
make it louder|volume|up
quieter|volume|down
turn the sound down|volume|down
volume up|volume|up
what time is it|time|None
what is the time now|time|None
what's today's date|time|None
who wrote War and Peace|server|None
what will the weather be in Madrid tomorrow|server|None
why is the sky blue|server|None
translate good morning into Russian|server|None
find a cafe nearby|server|None
despiértame a las siete de la mañana|alarm|07:00
pon una alarma a las 6:30|alarm|06:30
alarma a las ocho y cuarto|alarm|08:15
levántame mañana a las 5|alarm|05:00
tengo que levantarme a las seis cuarenta|alarm|06:40
pon un temporizador de 10 minutos|timer|10
cuenta atrás de cinco minutos|timer|5
temporizador de media hora|timer|30
avísame en 20 minutos para apagar la estufa|timer|20
temporizador de tres minutos|timer|3
apunta: comprar leche|note|leche
haz una nota llamar a mamá|note|mam
recuerda el código de la puerta 45|note|45
añade a notas la idea de la lámpara|note|mpara
anota recoger el paquete|note|paquete
enciende la radio|radio|None
pon alguna emisora de radio|radio|None
quiero escuchar la radio|radio|None
apaga la música|stop|None
para la radio|stop|None
deja de sonar|stop|None
sube el volumen|volume|up
más bajo|volume|down
baja el sonido|volume|down
más alto|volume|up
qué hora es|time|None
dime la hora|time|None
qué fecha es hoy|time|None
quién escribió Guerra y paz|server|None
qué tiempo hará mañana en Madrid|server|None
por qué el cielo es azul|server|None
traduce buenos días al inglés|server|None
busca un café cerca|server|None
'''
C=[l.split('|') for l in RAW.strip().splitlines()]
def f(n,d,**p): return {"type":"function","function":{"name":n,"description":d,"parameters":{"type":"object","properties":p,"required":list(p)}}}
st=lambda d,**k:dict(type="string",description=d,**k)
TOOLS=[f("alarm","Set an alarm clock to wake the user at a time of day",time=st("24-hour time HH:MM")),f("timer","Start a countdown timer or a reminder after some minutes",minutes=dict(type="integer",description="Number of minutes")),
f("note","Save a note with the user's text",text=st("Text of the note")),f("radio","Turn on the radio"),f("stop","Stop the music or the radio"),f("volume","Change the sound volume",direction=st("up or down",enum=["up","down"])),
f("time","Tell the current time or today's date"),f("server","Any other question: facts, weather, translation, search, places")]
ACTS=[t["function"]["name"] for t in TOOLS]
SYS='''Pick one action for the user's phrase (Russian, English or Spanish). Answer with JSON {"action","value"}.
alarm: value = wake-up time HH:MM. timer: value = minutes. note: value = text. radio, stop, time: value = "". volume: value = up or down. server: any other question, value = "".'''
SHOTS=[("разбуди в девять двадцать","alarm","09:20"),("set a timer for 7 minutes","timer","7"),("apunta: regar las plantas","note","regar las plantas"),("включи радио","radio",""),("silencio, para la música","stop",""),("louder please","volume","up"),("сколько сейчас времени","time",""),("cuál es la capital de Francia","server",""),("таймер на час","timer","60")]
def post(p,b):
    r=urllib.request.Request(f'http://127.0.0.1:{port}{p}',json.dumps(b).encode(),{'Content-Type':'application/json'}); return json.load(urllib.request.urlopen(r,timeout=60))
def ask(t):
    b={"temperature":0,"max_tokens":80,"chat_template_kwargs":{"enable_thinking":False}}
    if mode=='tools':
        s=[{"role":"developer","content":"You are a model that can do function calling with the following functions"}] if 'fg' in sys.argv[3] else [{"role":"system","content":"Call exactly one function for the user's request."}]
        b|={"messages":s+[{"role":"user","content":t}],"tools":TOOLS}
    else:
        m=[{"role":"system","content":SYS}]
        for u,a,v in SHOTS: m+=[{"role":"user","content":u},{"role":"assistant","content":json.dumps({"action":a,"value":v},ensure_ascii=False)}]
        b|={"messages":m+[{"role":"user","content":t}],"response_format":{"type":"json_schema","json_schema":{"name":"a","schema":{"type":"object","properties":{"action":{"enum":ACTS},"value":{"type":"string","maxLength":80}},"required":["action","value"],"additionalProperties":False}}}}
    try: r=post('/v1/chat/completions',b)
    except urllib.error.HTTPError as e: return None,'HTTP '+e.read().decode()[:150],0,0
    u=r['usage']; m=r['choices'][0]['message']; a=v=None
    try:
        if mode=='tools':
            c=(m.get('tool_calls') or [None])[0]
            if c: a=c['function']['name']; v=next(iter(json.loads(c['function']['arguments'] or '{}').values()),'')
            else:
                x=re.search(r'call:(\w+)\{(?:\w+:(?:<escape>)?(.*?)(?:<escape>)?)?\}',m.get('content') or '',re.S)
                if x: a,v=x[1],x[2] or ''
                else: a,v='server','TEXT '+(m.get('content') or '')[:40]
        else: d=json.loads(m['content']); a,v=d['action'],d['value']
    except Exception as e: v=f'BAD {e}'
    return a,str(v),u['prompt_tokens'],u['completion_tokens']
def ok(exp,arg,a,v):
    if a!=exp: return False,False
    if arg=='None': return True,True
    v=v.lower().strip()
    if exp=='alarm': v=v.zfill(5)
    if exp=='timer': v=re.sub(r'\D.*','',v)
    return True,(arg in v if exp=='note' else v==arg)
with ThreadPoolExecutor(4) as ex: R=list(ex.map(lambda c:ask(c[0]),C))
n={l:[0,0,0] for l in('ru','en','es')}; bad=[]; fake=0
for i,((t,e,g),(a,v,_,_)) in enumerate(zip(C,R)):
    l=('ru','en','es')[i//33]; x,y=ok(e,g,a,v); n[l][0]+=1; n[l][1]+=x; n[l][2]+=y
    if e=='server' and a not in('server',): fake+=1
    if not y: bad.append(f'{t} -> {a} {v[:50]}')
print(sys.argv[3],mode,'| total/action/action+value:',n,'all',sum(x[2] for x in n.values()),'of',len(C),'| questions taken for a command',fake,'| prompt tok',round(sum(r[2] for r in R)/len(R)),'out tok',round(sum(r[3] for r in R)/len(R)))
print('   '+'\n   '.join(bad[::max(1,len(bad)//14)]))
