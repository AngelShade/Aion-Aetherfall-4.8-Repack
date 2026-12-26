"""Stage the native Protectors Hall statue with the prepared server timing patch."""
import argparse,copy,hashlib,json,math,runpy,struct,sys,xml.etree.ElementTree as ET
from pathlib import Path
import sys as _ownership_sys
_ownership_sys.path.insert(0, str(next(p for p in Path(__file__).resolve().parents if p.name == 'client-mods') / 'dxvk'))
from client_ownership import independent as _owned_graphics, verify as _verify_graphics

HERE=Path(__file__).resolve().parent;ROOT=HERE.parents[1]
sys.path[:0]=[str(ROOT/'client-mods/expanded-warehouse'),str(ROOT/'client-mods/bundle-opening')]
from codec import read_pak,binary_xml,encode_binary_xml
from prepare_client import rebuild,parts
_HTML=runpy.run_path(str(ROOT/'client-mods/quest-red-journal/prepare.py'))
encode_html,decode_html,extend_archive=_HTML['encode_html'],_HTML['decode_html'],_HTML['extend_archive']

SPEC=json.loads((HERE/'statue.json').read_text())
SERVER_FILES=('npcs/npc_templates.xml','spawns/Npcs/110010000_Sanctum.xml','npc_teleporter.xml','teleport_location.xml','hotspot_template.xml')
ARCHIVES=('Data/NPCs/NPCs.pak','Data/FlightPath/FlightPath.pak','Data/World/World.pak','Data/Strings/Strings.pak','L10N/enu/Data/data.pak')
DIALOG_SOURCE='dialogs/lc1/lc1_teleport2.html'
DIALOG_MEMBER='dialogs/aetherfall_protectorshall_statue.html'
DIALOG_TOKEN='[%dic:STR_DIC_FLA31]'

def sha(b):return hashlib.sha256(b).hexdigest()
def semantic(e):return e.tag,tuple(e.attrib.items()),e.text,tuple(semantic(c) for c in e)
def require(condition,message):
    if not condition:raise ValueError(message)
def row(root,key,value):
    hits=[n for n in root if n.findtext(key)==str(value)]
    require(len(hits)==1,'Expected one native '+key+' '+str(value));return hits[0]
def settext(e,key,value):
    child=e.find(key)
    if child is None:child=ET.SubElement(e,key)
    child.text=str(value)
def landing():
    s=SPEC['spawn'];a=math.radians(s['heading']*3)
    return round(s['x']+2*math.cos(a),6),round(s['y']+2*math.sin(a),6),s['z']

def validate_server():
    d=ROOT/'game-server/data/static_data';trees={p:ET.parse(d/p).getroot() for p in SERVER_FILES}
    nid=int(SPEC['npcId']);nid_s=str(nid)
    require((150000<=nid<=299999) or (600000<=nid<=899999),'Client Game.dll rejects statue NPC ID '+nid_s)
    npc=trees[SERVER_FILES[0]].find("npc_template[@npc_id='%s']"%nid_s)
    require(npc is not None and npc.get('name_id')==str(SPEC['npcNameId']) and npc.get('ai')=='general','Missing native statue template')
    require(npc.find('talk_info').get('func_dialogs')=='44','Statue must keep native teleport interaction')
    spawns=trees[SERVER_FILES[1]].findall("spawn_map/spawn[@npc_id='%s']/spot"%nid_s)
    require(len(spawns)==1,'Expected one statue spawn');s=SPEC['spawn']
    require(all(float(spawns[0].get(k))==s[k] for k in ('x','y','z')) and int(spawns[0].get('h'))==s['heading'],'Statue coordinates changed')
    dest=trees[SERVER_FILES[3]].find("teleloc_template[@loc_id='9001']")
    require(dest is not None and tuple(float(dest.get(k)) for k in ('posX','posY','posZ'))==landing(),'Landing differs from server')
    hot=trees[SERVER_FILES[4]].find("hotspot_location[@id='86']")
    require(hot is not None and tuple(float(hot.get(k)) for k in ('x','y','z'))==landing() and int(hot.get('price'))==SPEC['hotspotBasePrice'],'Hotspot differs from server')
    for connection in SPEC['connections']:
        existing=trees[SERVER_FILES[2]].find("teleporter_template[@teleportId='%s']/locations/telelocation[@loc_id='9001']"%connection['airlineId'])
        outgoing=trees[SERVER_FILES[2]].find("teleporter_template[@npc_ids='%s']/locations/telelocation[@loc_id='%s']"%(nid_s,connection['airportId']))
        require(existing is not None and outgoing is not None and all(int(e.get('price'))==connection['fee'] and int(e.get('pricePvp'))==connection['fee'] and e.get('type')=='REGULAR' for e in (existing,outgoing)),'Bidirectional native fare differs')
    return {str(d/p):sha((d/p).read_bytes()) for p in SERVER_FILES}

def map_position(airports):
    # Calibrate the existing native city map against its three original stops;
    # the high floor shares X/Y with the city, without flattening world Z.
    locations=ET.parse(ROOT/'game-server/data/static_data/teleport_location.xml').getroot();points=[]
    for c in SPEC['connections']:
        a=row(airports,'id',c['airportId']);s=locations.find("teleloc_template[@loc_id='%s']"%c['airportId'])
        points.append((float(s.get('posX')),float(s.get('posY')),float(a.findtext('ui_map_pos_x')),float(a.findtext('ui_map_pos_y'))))
    x,y,_=landing();a,b,c=points
    det=(b[1]-c[1])*(a[0]-c[0])+(c[0]-b[0])*(a[1]-c[1]);require(det!=0,'City map anchors are collinear')
    wa=((b[1]-c[1])*(x-c[0])+(c[0]-b[0])*(y-c[1]))/det
    wb=((c[1]-a[1])*(x-c[0])+(a[0]-c[0])*(y-c[1]))/det;wc=1-wa-wb
    return round(wa*a[2]+wb*b[2]+wc*c[2]),round(wa*a[3]+wb*b[3]+wc*c[3])

def npc(root):
    nid=int(SPEC['npcId'])
    require((150000<=nid<=299999) or (600000<=nid<=899999),'Client Game.dll rejects statue NPC ID '+str(nid))
    require(not any(n.findtext('id')==str(nid) for n in root),'Custom NPC already exists')
    clone=copy.deepcopy(row(root,'id',SPEC['modelNpcId']))
    for k,v in dict(id=nid,name='Aetherfall_ProtectorsHall_Statue',desc=SPEC['npcString'],airlines_name=SPEC['airline']).items():settext(clone,k,v)
    insert_at=next((i for i,existing in enumerate(root) if int(existing.findtext('id'))>nid),len(root))
    root.insert(insert_at,clone)

def hotspot(root):
    require(not any(n.findtext('id')==str(SPEC['hotspotId']) for n in root),'Hotspot ID collision')
    clone=copy.deepcopy(row(root,'id',79));x,y,z=landing()
    for k,v in dict(id=SPEC['hotspotId'],name=SPEC['hotspot'],desc=SPEC['destinationString'],x=x,y=y,z=z,dir=SPEC['spawn']['heading']*3).items():settext(clone,k,v)
    root.append(clone)

def airports(root):
    require(not any(n.findtext('id')==str(SPEC['airportId']) or n.findtext('name')==SPEC['airport'] for n in root),'Airport collision')
    clone=copy.deepcopy(row(root,'id',25));x,y=map_position(root)
    for k,v in dict(id=SPEC['airportId'],name=SPEC['airport'],desc=SPEC['destinationString'],ui_map_pos_x=x,ui_map_pos_y=y).items():settext(clone,k,v)
    root.append(clone)

def add_route(parent,name,fee):
    require(not any(n.findtext('airport_name')==name for n in parent),'Duplicate native route')
    e=ET.SubElement(parent,'data')
    for k,v in dict(airport_name=name,fee=fee,pvpon_fee=fee,required_quest=0,flight_path_group_id=0).items():settext(e,k,v)

def airlines(root):
    require(not any(n.findtext('id')==str(SPEC['airlineId']) or n.findtext('name')==SPEC['airline'] for n in root),'Airline collision')
    clone=copy.deepcopy(row(root,'id',102));settext(clone,'id',SPEC['airlineId']);settext(clone,'name',SPEC['airline']);settext(clone,'cur_airport_name',SPEC['airport'])
    destinations=clone.find('airline_list');destinations.clear()
    for connection in SPEC['connections']:
        add_route(destinations,connection['airport'],connection['fee'])
        add_route(row(root,'id',connection['airlineId']).find('airline_list'),SPEC['airport'],connection['fee'])
    root.append(clone)

def strings(root,is_npc):
    identity=SPEC['npcNameId'] if is_npc else SPEC['destinationNameId'];key=SPEC['npcString'] if is_npc else SPEC['destinationString'];body=SPEC['name'] if is_npc else SPEC['destinationName']
    require(not any(n.findtext('id')==str(identity) or n.findtext('name')==key for n in root),'Custom string collision')
    e=ET.SubElement(root,'string')
    for k,v in dict(id=identity,name=key,body=body).items():settext(e,k,v)

def transform(raw,fn):
    root=binary_xml(raw) if raw[:1]==b'\x80' else ET.fromstring(raw);fn(root)
    result=encode_binary_xml(root) if raw[:1]==b'\x80' else ET.tostring(root,encoding='utf-8')
    roundtrip=binary_xml(result) if raw[:1]==b'\x80' else ET.fromstring(result)
    require(semantic(root)==semantic(roundtrip),'Native XML roundtrip changed fields')
    return result

def statue_dialog(source_bytes):
    source_html=decode_html(source_bytes,Path(DIALOG_SOURCE).name)
    require(DIALOG_TOKEN in source_html,'Expected retail statue inscription token in '+DIALOG_SOURCE)
    html=source_html.replace(DIALOG_TOKEN,SPEC['destinationName'])
    tree=ET.fromstring(html)
    page=tree.find("HtmlPage[@name='select_quest']")
    require(page is not None and page.findtext('npcfuncs/airline_service')=='Teleport','Unexpected statue dialog structure in '+DIALOG_SOURCE)
    encoded=encode_html(html,Path(DIALOG_MEMBER).name)
    require(decode_html(encoded,Path(DIALOG_MEMBER).name)==html,'Statue dialog lowercase roundtrip failed')
    require(decode_html(encoded,'Aetherfall_ProtectorsHall_Statue.html')==html,'Statue dialog mixed-case roundtrip failed')
    return encoded,html

def dialog_updates(path):
    with read_pak(path) as z:
        infos=set(z.namelist())
        require(DIALOG_SOURCE in infos,'Missing retail statue dialog '+DIALOG_SOURCE)
        encoded,html=statue_dialog(z.read(DIALOG_SOURCE))
        if DIALOG_MEMBER in infos:
            if z.read(DIALOG_MEMBER)==encoded:
                return {},{},dict(member=DIALOG_MEMBER,source=DIALOG_SOURCE,alreadyUpToDate=True,bytes=len(encoded),sha256=sha(encoded))
            return {DIALOG_MEMBER:encoded},{},dict(member=DIALOG_MEMBER,source=DIALOG_SOURCE,mode='replace',bytes=len(encoded),sha256=sha(encoded))
    return {},{DIALOG_MEMBER:encoded},dict(member=DIALOG_MEMBER,source=DIALOG_SOURCE,mode='add',bytes=len(encoded),sha256=sha(encoded))

def archive(path,transforms,raw_replacements=None,additions=None):
    raw_replacements=raw_replacements or {};additions=additions or {}
    before=path.read_bytes()
    with read_pak(path) as z:
        infos={e.filename:e for e in z.infolist()};require(set(transforms).issubset(infos),'Missing native archive member')
        replacements={name:transform(z.read(name),fn) for name,fn in transforms.items()}
        replacements.update(raw_replacements)
    if additions:
        after=extend_archive(before,replacements,additions)
    else:
        after,_=rebuild(before,replacements,infos)
    old,_,_,v=parts(before);new,_,_,nv=parts(after)
    require(list(new)==list(old)+list(additions) and v==nv,'Archive structure changed')
    touched=set(replacements)|set(additions)
    require(all(old[n][0]==new[n][0] for n in old if n not in touched),'Unrelated compressed member changed')
    return after,dict(changedEntries=list(replacements),addedEntries=list(additions),unchangedCompressedEntries=len(old)-len(set(replacements)&set(old)))

def prepare_dialog_only(client,output):
    client=client.resolve();output=output.resolve()
    require(not output.exists() and client not in output.parents and ROOT not in output.parents,'Use fresh external output')
    rel=ARCHIVES[4];pak_path=client/rel
    before_bytes=pak_path.read_bytes();before_sha=sha(before_bytes)
    raw_rep,add,info=dialog_updates(pak_path)
    output.mkdir(parents=True)
    def stage(r,data):
        p=output/r;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(data)
    if not raw_rep and not add:
        manifest=dict(feature='protectors-hall-statue-dialog',clientRoot=str(client),changed=False,file=rel,beforeSha256=before_sha,afterSha256=before_sha,dialog=info)
        stage('manifest.json',(json.dumps(manifest,indent=2)+'\n').encode())
        print('Protectors Hall statue dialog already up to date:',DIALOG_MEMBER)
        return
    after_bytes,proof=archive(pak_path,{},raw_rep,add)
    after_sha=sha(after_bytes)
    stage(rel,after_bytes)
    with read_pak(output/rel) as z:
        decoded=decode_html(z.read(DIALOG_MEMBER),'Aetherfall_ProtectorsHall_Statue.html')
        require(SPEC['destinationName'] in decoded and '<airline_service>Teleport</airline_service>' in decoded,'Staged dialog verification failed')
        member_count=len(z.namelist())
    old_members=len(parts(before_bytes)[0])
    manifest=dict(feature='protectors-hall-statue-dialog',clientRoot=str(client),changed=True,file=rel,
                  beforeSha256=before_sha,beforeBytes=len(before_bytes),afterSha256=after_sha,afterBytes=len(after_bytes),
                  beforeMembers=old_members,afterMembers=member_count,dialog=info,archiveEvidence=proof,
                  sourceHashes={str(p):sha(p.read_bytes()) for p in (HERE/'prepare.py',HERE/'statue.json')})
    stage('manifest.json',(json.dumps(manifest,indent=2)+'\n').encode())
    print('Prepared dialog-only stage:',rel,f'{old_members}->{member_count} members; {before_sha[:12]}->{after_sha[:12]}; no live writes.')

STRING_TRANSFORMS={'client_strings_npc.xml':lambda r:strings(r,True),'client_strings_etc.xml':lambda r:strings(r,False)}
LOCALE_TRANSFORMS={'strings/'+n:f for n,f in STRING_TRANSFORMS.items()}

def prepare(client,timing,output):
    client=client.resolve();timing=timing.resolve();output=output.resolve()
    require(not output.exists() and client not in output.parents and ROOT not in output.parents,'Use fresh external output')
    sources=validate_server();m=json.loads((timing/'manifest.json').read_text())
    require(m['feature']=='native-hotspot-server-timing' and Path(m['clientRoot'])==client,'Expected this original timing cohort')
    for e in m['files']:
        require(sha((timing/e['path']).read_bytes())==e['installed'],'Prepared timing payload changed')
        p=client/e['path'];require((sha(p.read_bytes()) if p.is_file() else None)==e['original'],'Current original changed')
    output.mkdir(parents=True)
    def stage(rel,data):
        p=output/rel;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(data)
    for p in timing.rglob('*'):
        if p.is_file() and p.relative_to(timing)!=Path('manifest.json'):stage(p.relative_to(timing).as_posix(),p.read_bytes())
    evidence={}
    dlg_rep,dlg_add,dlg_info=dialog_updates(client/ARCHIVES[4])
    transforms={ARCHIVES[0]:{'client_npcs_npc.xml':npc},ARCHIVES[1]:{'client_airports.xml':airports,'client_airline.xml':airlines},ARCHIVES[2]:{'client_zonemap_hotspot.xml':hotspot},ARCHIVES[3]:STRING_TRANSFORMS,ARCHIVES[4]:LOCALE_TRANSFORMS}
    for rel,changes in transforms.items():
        if rel==ARCHIVES[4]:
            payload,proof=archive(client/rel,changes,dlg_rep,dlg_add);evidence[rel]=dict(**proof,dialog=dlg_info)
        else:
            payload,proof=archive(client/rel,changes);evidence[rel]=proof
        stage(rel,payload)
    if not _owned_graphics(client):
        # Compose the English labels into the already verified incremental recovery
        # cohort. Validate every ownership hash before changing any tracking record.
        rel=ARCHIVES[4];state=json.loads((output/'Mods/GraphicsMenu/installed.json').read_text());package=json.loads((output/'Mods/GraphicsMenu/package/manifest.json').read_text())
        require(state['files']==package['files'],'Prepared graphics tracking differs')
        entry=next(e for e in state['files'] if e['path']==rel)
        baseline=Path(state['backupRoot']).relative_to(client).as_posix()+'/'+rel
        require(sha((output/baseline).read_bytes())==entry['original'] and sha((output/'Mods/GraphicsMenu/package'/rel).read_bytes())==entry['installed'],'English graphics recovery changed')
        base_dlg_rep,base_dlg_add,_=dialog_updates(output/baseline)
        base_payload,proof=archive(output/baseline,LOCALE_TRANSFORMS,base_dlg_rep,base_dlg_add);stage(baseline,base_payload)
        stage('Mods/GraphicsMenu/package/'+rel,(output/rel).read_bytes());entry.update(original=sha(base_payload),installed=sha((output/rel).read_bytes()));package['files']=state['files']
        stage('Mods/GraphicsMenu/installed.json',json.dumps(state,indent=2).encode());stage('Mods/GraphicsMenu/package/manifest.json',json.dumps(package,indent=2).encode())
    files=[]
    for p in sorted(output.rglob('*')):
        if not p.is_file() or p.name=='native-check.json':continue
        rel=p.relative_to(output).as_posix();prior=client/rel;old=sha(prior.read_bytes()) if prior.is_file() else None;new=sha(p.read_bytes())
        if old!=new:files.append(dict(path=rel,original=old,installed=new))
    m['files']=files;m['preserved']=[e for e in m['preserved'] if e['path']!=ARCHIVES[4]]
    m['sourceHashes'].update(sources);m['sourceHashes'].update({str(p):sha(p.read_bytes()) for p in HERE.iterdir() if p.is_file() and p.suffix in ('.py','.json')})
    m['statue']=dict(spec=SPEC,landing=landing(),archives=list(ARCHIVES),archiveEvidence=evidence,englishRecoveryPreserved=True,serverResources=list(sources))
    m['gameplayAcceptance']='User native Protectors Hall statue appearance, map labels/markers, outgoing/return trips, landing and configured timing pending'
    stage('manifest.json',(json.dumps(m,indent=2)+'\n').encode())
    print('Prepared combined original package:',len(files),'affected client/recovery files; named statue/model, map hotspot and bidirectional native routes; no live writes.')

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--client',type=Path,required=True);p.add_argument('--timing',type=Path);p.add_argument('--output',type=Path,required=True);p.add_argument('--dialog-only',action='store_true')
    a=p.parse_args()
    if a.dialog_only:prepare_dialog_only(a.client,a.output)
    else:
        require(a.timing is not None,'--timing is required unless --dialog-only is set')
        prepare(a.client,a.timing,a.output)
