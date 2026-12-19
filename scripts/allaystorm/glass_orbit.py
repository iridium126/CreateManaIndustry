"""Glass Orbit / 玻璃星轨. Run with Python, numpy, scipy, soundfile, pedalboard and an output directory argument."""
import numpy as np
import soundfile as sf
from scipy.signal import butter, sosfilt
from pathlib import Path
import sys
root=Path(__file__).resolve().parents[2]
sys.path.insert(0,str(root/'.local/storm-audio'))
from pedalboard import Pedalboard, Reverb, LowpassFilter
assets=root/'src/main/resources/assets/createmanaindustry/sounds/storm'
preview=Path(sys.argv[1])
for folder in (assets,preview): folder.mkdir(exist_ok=True,parents=True)
R=44100
rng=np.random.default_rng(126)
sin=lambda x:np.sin(2*np.pi*x)
hz=lambda n:440*2**((n-69)/12)
def clock(d): return np.arange(round(R*d))/R
def air(t,lo,hi):
    y=sosfilt(butter(2,[lo,hi],fs=R,btype='bandpass',output='sos'),rng.normal(size=len(t)))
    return y/y.std()
def edge(t,a,b): return np.minimum(1,t/a)*np.minimum(1,(t[-1]-t)/b)
def bell(f,d):
    t=clock(d)
    return edge(t,.006,.12)*sum(v*sin(t*f*k)*np.exp(-t*s/d) for k,v,s in [(1,1,4),(2.003,.36,7),(3.016,.13,11),(4.71,.09,19)])
def drop(f,d):
    t=clock(d)
    return sin(f*t-1.7*np.exp(-t*45))*edge(t,.004,.12)*np.exp(-5*t/d)
music=np.zeros((R*240,2),dtype=np.float32)
fx=np.zeros((R*48,2))
def put(buf,start,y,g,p=0):
    i=round(start*R)
    a=y[:,None]*g*np.sqrt([1-p,1+p])
    n=min(len(a),len(buf)-i)
    buf[i:i+n]+=a[:n]
    if n<len(a): buf[:len(a)-n]+=a[n:]
chords=[[38,57,60,64,65],[34,53,57,60,62],[41,53,57,60,67],[36,55,58,62,64],
        [38,53,57,60,64],[34,53,57,62,65],[31,53,58,62,69],[33,52,55,62,64],
        [34,53,57,60,62],[36,55,58,62,64],[38,53,57,60,65],[41,53,57,60,67],
        [31,53,58,62,69],[34,53,57,60,65],[33,52,55,61,64],[38,53,57,62,64]]
theme=[[74,81,76,77],[72,79,76,74],[74,81,84,81],[79,77,74,76],
       [77,84,81,79],[81,86,84,81],[79,77,74,72],[76,73,69,74]]
# Each entry selects two bars with their matching melody. Leave notes ringing
# across section boundaries and wrap the last bar into the first.
sections=[
    [0,1,2,3,4,5,6,7],  # exposition
    [6,4,2,0,3,1,4,7],  # lower register, long silences
    [2,5,4,1,0,6,3,7],  # contrary motion
    [4,0,6,5,2,1,5,7],  # echo canon
    [0,1,6,4,3,2,0,7],  # dissolve
]
for part,order in enumerate(sections):
    for i in range(16):
        ch=chords[2*order[i//2]+i%2]
        s=part*48+i*3
        for j,n in enumerate(ch):
            t=clock(4.6)
            f=hz(n)
            y=sum(sin(t*f*k+.04*sin(.31*t+j)+rng.random()) for k in (.998,1.002,1,2.001))
            put(music,s+j*.065,y*edge(t,1.05,1.6)**1.6,.044 if j else .079,[0,-.6,.45,-.25,.67][j])
        if (part==0 and 3<=i<14) or part==3 or (part==2 and i>=4) or (part==4 and i<6):
            for k in range(8):
                n=ch[[1,3,2,4,3,2,4,3][7-k if part==2 else k]]
                put(music,s+k*.375,bell(hz(n),1.35),.081 if k%3==0 else .039,.52*(-1)**k)
            for k in ([0,1.125,1.5,2.625] if i>=8 else [0,1.5]):
                put(music,s+k,drop(hz(ch[0]-5),.86),.11 if k==0 else .066)
        t=clock(5)
        put(music,s,air(t,110,520)*sin(t*.1)**2,.013,(-1)**i*.7)
    for phrase,index in enumerate(order):
        notes=theme[index]
        if part==2: notes=notes[::-1]
        for j,n in enumerate(notes):
            if part==1 and j%2 or part==4 and phrase>3 and j==1: continue
            at=48*part+phrase*6+[0,.75,1.875,3][j]
            if part==1: n-=12
            if part==3: put(music,at+1.5,bell(hz(n-12),3.8),.09,.44)
            for delay,g,p in [(0,.17,-.17),(.5625,.046,.67),(1.125,.023,-.7)]:
                put(music,at+delay,bell(hz(n),3.4),g,p)

# Keep pitched rhythmic material in a single clock. The second and third
# voices drift freely, so independent streaming starts never double a beat.
def space(x,cutoff=4600,wet=.42):
    board=Pedalboard([LowpassFilter(cutoff_frequency_hz=cutoff),
                      Reverb(room_size=.86,damping=.58,wet_level=wet,dry_level=.64,width=1)])
    return board(x.T.astype('float32'),R).T

def save(name,x,peak):
    path=assets/(name+'.ogg')
    x=x/np.max(abs(x))*peak
    with sf.SoundFile(path,'w',R,x.shape[1] if x.ndim==2 else 1,subtype='VORBIS') as f:
        for part in np.array_split(x,1+len(x)//16384): f.write(part)
    y,r=sf.read(path,dtype='float32')
    assert r==R and y.shape==x.shape and np.isfinite(y).all() and abs(y).max()<1
    print(name,len(y)/R,'s, peak',round(abs(y).max(),3),'rms',round(np.std(y),4))
    return y

def loop(x,cutoff,wet):
    # Warm the room from the preceding end before retaining one cycle.
    return space(np.concatenate([x[-8*R:],x]),cutoff,wet)[8*R:]

music=save('orbit',loop(music,5500,.29),.67)[:48*R].copy()
# Breath-like vowels. Sustain the open fifth with no beat or chord changes.
choir=np.zeros_like(music)
for i in range(24):
    t=clock(9)
    f=hz([50,57,62,69,74,81][i%6])
    phase=f*t+.065*sin(.23*t+rng.random())+.012*sin(4.7*t)
    voice=sum(sin(phase*k)*w for k,w in [(1,.7),(2,.36),(3,.14),(4,.055)])
    put(choir,i*2,voice*sin(t/18)**3,.14 if f<400 else .052,rng.uniform(-.8,.8))
choir=save('halo',loop(choir,2350,.66),.41)
t=clock(16)
wind=np.zeros(len(t))
for i in range(8):
    a=clock(6)
    breath=air(a,92,360)+.18*air(a,580,1300)
    wind+=np.roll(np.pad(breath*sin(a/12)**2,(0,10*R)),2*i*R)
wind=save('wind',loop(wind,1450,.32),.39)
# Resonances share the theme's bell partials and room. No sweeps, transients
# or rhythmic codes for individual attacks. Two registers and a bass bloom.
for name,notes,attack,events in [
    ('glint',[81,86,76],.09,[(6,.21,-.55),(6.36,.13,.4),(13.5,.22,.42)]),
    ('bloom',[62,69,74],.42,[(12,.2,.4),(20,.22,-.33),(29,.22,0)]),
    ('tide',[38,50,57,69],.2,[(21.65,.32,-.33),(30.45,.32,0),(39,.4,.18)])]:
    t=clock(4.8)
    y=np.zeros_like(t)
    for j,n in enumerate(notes):
        f=hz(n)
        phase=f*t+.027*sin(.45*t+j)
        e=(1-np.exp(-t/attack))*np.exp(-t*(1.25+j*.14))
        y+=e*(sin(phase)+.31*sin(2.003*phase)+.09*sin(3.016*phase))/(1+.32*j)
        y+=e*.12*air(t,f*.94,f*1.06)
    y=space(y,3200,.72)*edge(t,.04,.95)
    cue=save(name,y,.49)
    for at,g,p in events: put(fx,at,cue,g,p)
depth=sum(np.exp(-((t0-clock(48))/3.3)**2) for t0 in (7,14,22,31,39))
stems={'Orbit':music*.68,'Halo':choir*(.16+.32*depth[:,None]),
       'Wind':np.column_stack([np.tile(wind,3),np.tile(np.roll(wind,5*R),3)])*.11,
       'Resonance':fx}
rpp=['<REAPER_PROJECT 0.1 "7.86"','  TEMPO 80 4 4']
for name,y in stems.items():
    sf.write(preview/(name+'.wav'),y,R,subtype='PCM_24')
    rpp.extend(['  <TRACK','    NAME "'+name+'"','    <ITEM','      POSITION 0',
                '      LENGTH 48','      <SOURCE WAVE','        FILE "'+name+'.wav"',
                '      >','    >','  >'])
(preview/'Glass-Orbit.rpp').write_text('\n'.join(rpp+['>','']))
mix=sum(stems.values())*edge(clock(48),1,2.5)[:,None]
assert abs(mix).max()<1
sf.write(preview/'Audition-II.wav',mix,R)
print('mix peak',abs(mix).max(),'RMS',np.std(mix))
