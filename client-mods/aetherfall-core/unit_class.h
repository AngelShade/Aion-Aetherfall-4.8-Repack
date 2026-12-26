// Unit class and party member object IDs exactly as native code resolves them; nothing is inferred.
// Target/target of target (Game.dll 0x8bb350..0x8bb57e): object ID -> handle map (0x1313000) ->
// entity; entity kinds 1 and 2 are characters whose creature component answers vtable +0x248 with
// the class. The target record's fallback (+0x9c) alone does not establish a character,
// so unresolved entities return none. Party (0x6e8348): the party getter 0x17d020 copies each member's
// object ID (+0x04, from creature +0x30 at 0x17a186 and compared at 0x17d2db), class byte (+0x38)
// and name (+0x3f, from creature +0x46, 0x1a wide characters at 0x17a1f2).
// Class IDs are the protocol's PlayerClass values 0..16; names are STR_CLASS_NAME_* strings.
namespace unit_class {
constexpr size_t OBJECT_HANDLES=0x1313000,ENTITIES=0xeccdc8,PARTY_RECORD=0x17d020;
constexpr size_t PARTY_BYTES=0xcc98,PARTY_COUNTS=0x4c,PARTY_MEMBERS=0x50,GROUP_STRIDE=0x32f4,MEMBER_STRIDE=0x87e;
constexpr size_t PARTY_FLAGS=0x3b,PARTY_AURA_COUNT=0x7b,PARTY_AURAS=0x7d;
static_assert(PARTY_AURAS+size_t(AURA_LIMIT)*sizeof(Aura)<=MEMBER_STRIDE,"party member aura array fits stride");
// Native aura slot classification (Game.dll 0x6501e0 / 0x651360 & SkillTargetSlot):
// bit 0 (1):  slot 1 (DEBUFF)
// bit 1 (2):  slot 4 (SPEC2 - soul sickness / special debuff; DlgDebuffStatus includes slot 1 || 4)
// bit 2 (4):  slot 0 (BUFF, excluding synthetic 0xc738..0xcb1f boost/VIP icons)
// bit 3 (8):  slot 3 (SPEC - special buff, excluding 0xc738..0xcb1f)
// bit 4 (16): slot 2 (CHANT - Chanter mantra)
// bit 5 (32): slot 5 (BOOST) or synthetic 0xc738..0xcb1f (e.g. 0xc74c Energy of Repose / VIP)
constexpr int AURA_DEBUFF=1,AURA_SPEC2=2,AURA_BUFF=4,AURA_SPEC=8,AURA_CHANT=16,AURA_BOOST=32;
constexpr int32_t BOOST_SKILL_MIN=0xc738,BOOST_SKILL_MAX=0xcb1f;
constexpr int NONE=0x11;
alignas(16) unsigned char party[PARTY_BYTES];

inline int aura_mask(const Aura* list,int count){
    if(!list || count<=0)return 0;
    if(count>AURA_LIMIT)count=AURA_LIMIT;
    int mask=0;
    for(int i=0;i<count;++i){
        const Aura& a=list[i];
        if(a.skill<=0)continue;
        const bool boost_id=a.skill>=BOOST_SKILL_MIN && a.skill<=BOOST_SKILL_MAX;
        if(a.slot==1)mask|=AURA_DEBUFF;
        else if(a.slot==4)mask|=AURA_SPEC2;
        else if(a.slot==5 || (boost_id && (a.slot==0 || a.slot==3)))mask|=AURA_BOOST;
        else if(a.slot==0)mask|=AURA_BUFF;
        else if(a.slot==3)mask|=AURA_SPEC;
        else if(a.slot==2)mask|=AURA_CHANT;
    }
    return mask;
}

int name_id(int c){return c<12?240000+c:904314+(c-12);}
// Resolve a spawned world object ID through the native handle map (0x1313000 -> 0xeccdc8).
Ptr entity_of_object(int id){
    if(id<=0)return nullptr;
    Ptr head=global<Ptr>(OBJECT_HANDLES);
    if(!readable(head,0x28))return nullptr;
    Ptr node=field<Ptr>(head,8),found=head;
    for(int guard=0;readable(node,0x28) && !field<char>(node,0x21) && guard<64;++guard){
        if(field<unsigned>(node,0x18)<unsigned(id))node=field<Ptr>(node,0x10);
        else{found=node;node=field<Ptr>(node,0);}
    }
    if(found==head || !readable(found,0x28) || unsigned(id)<field<unsigned>(found,0x18))return nullptr;
    Ptr entities=global<Ptr>(ENTITIES);
    if(!readable(entities,sizeof(Ptr)))return nullptr;
    Ptr entity=method<Ptr(*)(Ptr,uint16_t)>(entities,0x30)(entities,field<uint16_t>(found,0x1c));
    return readable(entity,sizeof(Ptr))?entity:nullptr;
}
// The creature's class for a verified character, NONE for anything else.
int of_object(int id){
    Ptr entity=entity_of_object(id);
    if(!entity)return NONE;
    Ptr components=method<Ptr(*)(Ptr)>(entity,0xc0)(entity);
    Ptr creature=nullptr;
    if(readable(components,sizeof(Ptr)))method<void(*)(Ptr,int,Ptr*)>(components,0x50)(components,1,&creature);
    if(!readable(creature,0x38) || field<int>(creature,0x30)!=id)return NONE;
    if(!field<int>(creature,0x34))return NONE;
    int kind=method<uint16_t(*)(Ptr)>(entity,0x318)(entity);
    if(kind!=1 && kind!=2)return NONE;
    int c=method<int(*)(Ptr)>(creature,0x248)(creature);
    return c>=0 && c<NONE?c:NONE;
}
// A party member's live object ID and class by the name its row shows (UTF-8).
bool member_info(const char* name,int& object_id,int& cls){
    object_id=0;cls=NONE;
    wchar_t want[32]{};
    if(!name || !*name || !MultiByteToWideChar(CP_UTF8,0,name,-1,want,31))return false;
    native<void(*)(Ptr,Ptr)>(PARTY_RECORD)(game()+INFO,party);
    for(int g=0;g<4;++g){
        int count=party[PARTY_COUNTS+g];  // empty groups (and no party: the getter only clears) count 0
        for(int m=0;m<count && m<6;++m){
            const unsigned char* member=party+PARTY_MEMBERS+size_t(g)*GROUP_STRIDE+size_t(m)*MEMBER_STRIDE;
            wchar_t have[26]{};std::memcpy(have,member+0x3f,25*sizeof(wchar_t));
            if(std::wcscmp(have,want))continue;
            int id=0;std::memcpy(&id,member+4,sizeof id);
            object_id=id>0?id:0;
            int c=static_cast<signed char>(member[0x38]);
            cls=c>=0 && c<NONE?c:NONE;
            return true;
        }
    }
    return false;
}
// A party member by the name its row shows (UTF-8).
int of_member(const char* name){
    int id=0,cls=NONE;
    return member_info(name,id,cls)?cls:NONE;
}
// One party member's aura bitmask by name (UTF-8); -1 when absent or offline/hidden (member+0x3b & 2, 0x657507).
int party_aura_mask(const char* name){
    wchar_t want[32]{};
    if(!name || !*name || !MultiByteToWideChar(CP_UTF8,0,name,-1,want,31))return -1;
    native<void(*)(Ptr,Ptr)>(PARTY_RECORD)(game()+INFO,party);
    for(int g=0;g<4;++g){
        int count=party[PARTY_COUNTS+g];
        for(int m=0;m<count && m<6;++m){
            const unsigned char* member=party+PARTY_MEMBERS+size_t(g)*GROUP_STRIDE+size_t(m)*MEMBER_STRIDE;
            if(member[PARTY_FLAGS]&2)continue;
            wchar_t have[26]{};std::memcpy(have,member+0x3f,25*sizeof(wchar_t));
            if(std::wcscmp(have,want))continue;
            int16_t aura_count=0;std::memcpy(&aura_count,member+PARTY_AURA_COUNT,sizeof aura_count);
            if(aura_count<=0 || aura_count>AURA_LIMIT)return 0;
            return aura_mask(reinterpret_cast<const Aura*>(member+PARTY_AURAS),aura_count);
        }
    }
    return -1;
}
// All active party/alliance members in one PARTY_RECORD call as "name\tmask\n" lines.
size_t party_aura_states(char* out,size_t cap){
    if(!out || cap==0)return 0;
    native<void(*)(Ptr,Ptr)>(PARTY_RECORD)(game()+INFO,party);
    size_t pos=0;
    for(int g=0;g<4;++g){
        int count=party[PARTY_COUNTS+g];
        for(int m=0;m<count && m<6;++m){
            const unsigned char* member=party+PARTY_MEMBERS+size_t(g)*GROUP_STRIDE+size_t(m)*MEMBER_STRIDE;
            if(member[PARTY_FLAGS]&2)continue;
            wchar_t have[26]{};std::memcpy(have,member+0x3f,25*sizeof(wchar_t));
            char utf8[128]{};
            int len=WideCharToMultiByte(CP_UTF8,0,have,int(wcsnlen(have,25)),utf8,int(sizeof utf8)-1,nullptr,nullptr);
            if(len<=0)continue;
            utf8[len]='\0';
            if(std::strpbrk(utf8,"\t\r\n"))continue;
            int16_t aura_count=0;std::memcpy(&aura_count,member+PARTY_AURA_COUNT,sizeof aura_count);
            int mask=(aura_count>0 && aura_count<=AURA_LIMIT)
                ?aura_mask(reinterpret_cast<const Aura*>(member+PARTY_AURAS),aura_count):0;
            int wrote=std::snprintf(out+pos,cap-pos,"%s\t%d\n",utf8,mask);
            if(wrote<=0 || size_t(wrote)>=cap-pos)return pos;
            pos+=size_t(wrote);
        }
    }
    return pos;
}
}
