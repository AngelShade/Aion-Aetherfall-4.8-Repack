"""Stage the client's Sarpan map entry: one record in WorldId.xml, inside Data/World/World.pak."""
import argparse,copy,hashlib,json,sys
from pathlib import Path

HERE=Path(__file__).resolve().parent;ROOT=HERE.parents[1]
sys.path[:0]=[str(ROOT/'client-mods/expanded-warehouse'),str(ROOT/'client-mods/bundle-opening')]
from codec import read_pak,binary_xml,encode_binary_xml
from prepare_client import rebuild,parts

ARCHIVE='Data/World/World.pak'
MEMBER='WorldId.xml'
MAP_ID,FOLDER='600020000','LDF4a'
TEMPLATE_ID='600010000'
OVERRIDES={'id':MAP_ID,'no_return_battlefield':'0','show_pvp_option_area':'0','show_pvp_state':'0'}

def sha(b):return hashlib.sha256(b).hexdigest()
def semantic(e):return e.tag,tuple(e.attrib.items()),e.text,tuple(semantic(c) for c in e)
def require(condition,message):
    if not condition:raise ValueError(message)

def add_map(raw):
    root=binary_xml(raw)
    require(not any(e.get('id')==MAP_ID for e in root),'WorldId.xml already has map '+MAP_ID)
    before=[semantic(e) for e in root]
    at=next((i for i,e in enumerate(root) if e.get('id')==TEMPLATE_ID),None)
    require(at is not None,'WorldId.xml has no map '+TEMPLATE_ID+' to copy')
    entry=copy.deepcopy(root[at]);entry.text=FOLDER
    for key,value in OVERRIDES.items():
        require(key in entry.attrib,'Map '+TEMPLATE_ID+' has no '+key);entry.set(key,value)
    root.insert(at+1,entry)
    result=encode_binary_xml(root);check=[semantic(e) for e in binary_xml(result)]
    require(check[:at+1]+check[at+2:]==before,'Another map entry changed')
    return result

def prepare(client,output):
    client=client.resolve();output=output.resolve()
    require(not output.exists() and client not in output.parents and ROOT not in output.parents,'Use fresh external output')
    require((client/'Levels'/FOLDER).is_dir() or (client/'Levels'/FOLDER.lower()).is_dir(),'The client has no Levels/'+FOLDER)
    path=client/ARCHIVE;before=path.read_bytes()
    with read_pak(path) as z:
        infos={e.filename:e for e in z.infolist()}
        require(MEMBER in infos,'Missing '+MEMBER)
        content=add_map(z.read(MEMBER))
    after,_=rebuild(before,{MEMBER:content},infos)
    old,new=parts(before)[0],parts(after)[0]
    require(list(old)==list(new) and all(old[n][0]==new[n][0] for n in old if n!=MEMBER),'Another archive member changed')
    target=output/ARCHIVE;target.parent.mkdir(parents=True);target.write_bytes(after)
    with read_pak(target) as z:require(z.read(MEMBER)==content,'Staged archive does not read back')
    (output/'manifest.json').write_text(json.dumps(dict(feature='sarpan-restoration',file=ARCHIVE,original=sha(before),installed=sha(after)),indent=2)+'\n')
    print('Prepared',target,'with map',MAP_ID+'; no live writes.')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--client',type=Path,required=True);p.add_argument('--output',type=Path,required=True)
    a=p.parse_args();prepare(a.client,a.output)
