// Backdrop-only native rendering policy. Included in the bridge namespace.
// Native SetAlpha/SetColor and animations retain their own state. The user
// multiplier is applied to a local copy of the skin colour at every draw.
#include "aion2_window_motion.h"
struct Backdrop {
    int id,type; char path[256]; Ptr target,owner; void** native_class; float alpha; int next;
    const OpeningMotion* opening=nullptr;
    ULONGLONG opened=0;
};
struct ActiveOpening {
    int id=0;
    Ptr owner=nullptr;
    const OpeningMotion* motion=nullptr;
    ULONGLONG opened=0;
};
constexpr int OPENING_LIMIT=32;
ActiveOpening active_openings[OPENING_LIMIT]{};
int active_opening_count=0;
bool opening_prune_needed=false;
constexpr int BACKDROP_LIMIT=1024;
Backdrop backdrops[BACKDROP_LIMIT]{};
int backdrop_count=0;
constexpr size_t BACKDROP_BUCKETS=2048;
int backdrop_buckets[BACKDROP_BUCKETS]{};
size_t backdrop_bucket(Ptr target){return (reinterpret_cast<uintptr_t>(target)>>4)%BACKDROP_BUCKETS;}
void index_backdrops(){
    std::memset(backdrop_buckets,0,sizeof backdrop_buckets);
    for(int i=0;i<backdrop_count;++i){
        auto slot=backdrop_bucket(backdrops[i].target);
        backdrops[i].next=backdrop_buckets[slot];backdrop_buckets[slot]=i+1;
    }
}

bool backdrop_live(const Backdrop& b){
    // Resolve the current instance before touching a retained target. Closing,
    // replacing or reusing a native object cannot transfer opacity to another
    // widget that happens to occupy the same address.
    if(dialog(b.id)!=b.owner || pin_target(b.id,b.path,b.type)!=b.target)return false;
    return *static_cast<void***>(b.target)==b.native_class;
}
void remove_backdrop(int index){
    Backdrop previous=backdrops[index];
    backdrops[index]=backdrops[--backdrop_count];
    index_backdrops();
    if(backdrop_live(previous))unhook(previous.target);
}
// Retiring a selection never touches its target (unhook is pass-through), so
// compact the table first and rebuild the draw index once.
void prune_backdrops(){
    int kept=0;
    for(int i=0;i<backdrop_count;++i){
        const auto& b=backdrops[i];
        if((b.alpha!=1 || b.opening) && backdrop_live(b))backdrops[kept++]=b;
    }
    if(kept==backdrop_count)return;
    backdrop_count=kept;index_backdrops();
}
void clear_backdrops(){
    backdrop_count=0;active_opening_count=0;opening_prune_needed=false;index_backdrops();
}
void purge_dialog_slot(int id){
    if(id<=0)return;
    int kept_openings=0;
    for(int i=0;i<active_opening_count;++i){
        if(active_openings[i].id!=id)active_openings[kept_openings++]=active_openings[i];
    }
    active_opening_count=kept_openings;
    int kept=0;
    for(int i=0;i<backdrop_count;++i){
        if(backdrops[i].id!=id)backdrops[kept++]=backdrops[i];
    }
    if(kept!=backdrop_count){
        backdrop_count=kept;
        index_backdrops();
    }
}

// Runs for every selected skin draw, every frame. backdrop_live's full path
// resolution runs when selections are made and pruned; a draw needs only the
// same owner dialog in its slot and the same object class at this address.
bool backdrop_current(const Backdrop& b,Ptr self){
    return b.target==self && dialog(b.id)==b.owner && *static_cast<void***>(self)==b.native_class;
}
Backdrop* drawn_backdrop(Ptr self){
    for(int link=backdrop_buckets[backdrop_bucket(self)];link;link=backdrops[link-1].next){
        auto& b=backdrops[link-1];
        if(backdrop_current(b,self))return &b;
    }
    return nullptr;
}
float opening_factor(int id,Ptr owner,ULONGLONG now){
    if(!active_opening_count || !aion2_atlas::active)return 1.f;
    for(int i=0;i<active_opening_count;++i){
        const auto& entry=active_openings[i];
        if(entry.id!=id || entry.owner!=owner)continue;
        const float elapsed=float(now-entry.opened);
        if(elapsed>=entry.motion->duration_ms){
            opening_prune_needed=true;
            return 1.f;
        }
        return opening_motion_alpha(*entry.motion,elapsed);
    }
    return 1.f;
}
float draw_alpha(Backdrop& backdrop){
    if(!aion2_atlas::active)return backdrop.alpha;
    const ULONGLONG now=GetTickCount64();
    if(backdrop.opening){
        const float elapsed=float(now-backdrop.opened);
        if(elapsed>=backdrop.opening->duration_ms){
            backdrop.opening=nullptr;
            if(backdrop.alpha==1.f)opening_prune_needed=true;
            return backdrop.alpha;
        }
        return backdrop.alpha*opening_motion_alpha(*backdrop.opening,elapsed);
    }
    if(active_opening_count){
        const float factor=opening_factor(backdrop.id,backdrop.owner,now);
        if(factor<1.f)return backdrop.alpha*factor;
    }
    return backdrop.alpha;
}
void draw_backdrop(Ptr self,size_t slot,int state,const float* colour,float x,float y,Ptr clip){
    Table* table=own_table(self);
    if(!table)return;  // called only through one of our guarded native class slots
    auto original=reinterpret_cast<DrawSkinFn>(table->original[slot/8]);
    // Native rendering does not scan the complete selected-widget catalogue.
    if(auto* b=drawn_backdrop(self)){
        // Zero means no selected skin draw in every renderer mode. Children,
        // text and icons are separate native draws and remain visible.
        const float alpha=draw_alpha(*b);
        if(alpha==0)return;
        if(!colour){original(self,state,colour,x,y,clip);return;}
        float adjusted[4];std::memcpy(adjusted,colour,sizeof adjusted);
        // Preserve native fade/state alpha, RGB, geometry and clipping. Zero
        // stays zero; every positive setting only reduces the native opacity.
        adjusted[3]*=alpha;
        original(self,state,adjusted,x,y,clip);
        return;
    }
    original(self,state,colour,x,y,clip);
}
void backdrop_draw(Ptr self,int state,const float* colour,float x,float y,Ptr clip){
    draw_backdrop(self,DRAW_SKIN,state,colour,x,y,clip);
}
void backdrop_draw_absolute(Ptr self,int state,const float* colour,float x,float y,Ptr clip){
    draw_backdrop(self,DRAW_SKIN_ABSOLUTE,state,colour,x,y,clip);
}
void draw_backdrop_bytes(Ptr self,size_t slot,int state,Ptr bounds,unsigned char r,unsigned char g,unsigned char blue,unsigned char alpha,float angle,float depth){
    Table* table=own_table(self);
    if(!table)return;
    auto original=reinterpret_cast<DrawSkinBytesFn>(table->original[slot/8]);
    if(auto* b=drawn_backdrop(self)){
        const float factor=draw_alpha(*b);
        if(factor==0)return;
        alpha=static_cast<unsigned char>(std::floor(float(alpha)*factor+.5f));
    }
    original(self,state,bounds,r,g,blue,alpha,angle,depth);
}
void backdrop_draw_bytes(Ptr self,int state,Ptr bounds,unsigned char r,unsigned char g,unsigned char b,unsigned char a,float angle,float depth){
    draw_backdrop_bytes(self,DRAW_SKIN_BYTES,state,bounds,r,g,b,a,angle,depth);
}
void backdrop_draw_bytes_absolute(Ptr self,int state,Ptr bounds,unsigned char r,unsigned char g,unsigned char b,unsigned char a,float angle,float depth){
    draw_backdrop_bytes(self,DRAW_SKIN_BYTES_ABSOLUTE,state,bounds,r,g,b,a,angle,depth);
}

bool set_backdrop(int id,const char* path,int type,Ptr target,float alpha,const OpeningMotion* opening=nullptr,ULONGLONG opened_override=0){
    Ptr owner=dialog(id);
    if(!owner || std::strlen(path)>=sizeof backdrops[0].path)return false;
    // Re-selecting an unchanged live widget is the common periodic case.
    for(int link=backdrop_buckets[backdrop_bucket(target)];link;link=backdrops[link-1].next){
        const auto& b=backdrops[link-1];
        if(!opening && b.id==id && b.alpha==alpha && backdrop_current(b,target) && !std::strcmp(b.path,path))return true;
    }
    int existing=-1;
    for(int i=0;i<backdrop_count;++i)
        if((backdrops[i].id==id && !std::strcmp(backdrops[i].path,path)) || backdrops[i].target==target){existing=i;break;}
    if(alpha==1 && !opening && (existing<0 || !backdrops[existing].opening)){
        if(existing>=0)remove_backdrop(existing);
        return true;
    }
    Table* known=own_table(target);
    void** vt=known?known->original:*static_cast<void***>(target);
    // Both float-colour and byte-RGBA rendering paths are supported. UIDialog's
    // native Draw switches between them; omitting +3e0 leaves an opaque path.
    // custom renderers are refused rather than substituting a guessed ABI.
    // A held class measured its table once; do not query memory per slot again.
    if((known?known->slots:vtable_slots(vt))<=DRAW_SKIN_BYTES_ABSOLUTE/8 || vt[DRAW_SKIN/8]!=game()+0x5aed00 || vt[DRAW_SKIN_ABSOLUTE/8]!=game()+0x5aed90
       || vt[DRAW_SKIN_BYTES/8]!=game()+0x5aee20 || vt[DRAW_SKIN_BYTES_ABSOLUTE/8]!=game()+0x5aeee0)return false;
    const unsigned char prolog[]={0x48,0x83,0xec,0x58,0x48,0x8b,0x01};
    if(std::memcmp(game()+0x5aed00,prolog,sizeof prolog) || std::memcmp(game()+0x5aed90,prolog,sizeof prolog))return false;
    const unsigned char byte_prolog[]={0x48,0x83,0xec,0x78,0x48,0x8b,0x01};
    if(std::memcmp(game()+0x5aee20,byte_prolog,sizeof byte_prolog) || std::memcmp(game()+0x5aeee0,byte_prolog,sizeof byte_prolog))return false;
    if(existing<0){
        if(backdrop_count==BACKDROP_LIMIT)return false;
        existing=backdrop_count++;
    }
    auto& b=backdrops[existing];Ptr previous_target=b.target;
    // Recreated targets replace an address only; the old object is never
    // written. Its current owner/path must still resolve before unhooking.
    if(b.target && (!backdrop_current(b,target) || b.id!=id)){
        Backdrop prior=b;b=Backdrop{};
        if(backdrop_live(prior))unhook(prior.target);
    }
    if(opening){
        if(b.target && backdrop_current(b,target) && b.id==id)alpha=b.alpha;
        b.opening=opening;
        b.opened=opened_override?opened_override:GetTickCount64();
    }
    const bool keep_path=opening && previous_target==target && b.id==id && backdrop_current(b,target);
    b.id=id;b.type=type;b.target=target;b.owner=owner;
    b.native_class=own_table(target)?own_table(target)->native:vt;b.alpha=alpha;
    if(!keep_path)std::memcpy(b.path,path,std::strlen(path)+1);
    if(previous_target!=target || existing==backdrop_count-1)index_backdrops();
    if(!hook(target)){remove_backdrop(existing);return false;}
    return true;
}
void expire_opening_motions(ULONGLONG now){
    int kept=0;
    for(int i=0;i<active_opening_count;++i){
        const auto& entry=active_openings[i];
        if(aion2_atlas::active && float(now-entry.opened)<entry.motion->duration_ms && dialog(entry.id)==entry.owner)
            active_openings[kept++]=entry;
        else opening_prune_needed=true;
    }
    active_opening_count=kept;
    if(!opening_prune_needed)return;
    opening_prune_needed=false;
    for(int i=0;i<backdrop_count;++i){
        auto& b=backdrops[i];
        if(b.opening && (!aion2_atlas::active || float(now-b.opened)>=b.opening->duration_ms))
            b.opening=nullptr;
    }
    prune_backdrops();
}
void tick_opening_motions(){
    if(active_opening_count || opening_prune_needed)expire_opening_motions(GetTickCount64());
}
void attach_opening_children(int id,Ptr parent,const char* path,const OpeningMotion* motion,ULONGLONG now,int depth,int& budget){
    if(!parent || depth>24 || budget<=0 || !readable(parent,0x2a8))return;
    Ptr head=field<Ptr>(parent,0x2a0);
    if(!head || !readable(head,0x18))return;
    Ptr node=field<Ptr>(head,0);
    for(int index=1;node && node!=head && budget>0;++index){
        if(index>512 || !readable(node,0x18))return;
        Ptr entry=field<Ptr>(node,0x10);
        if(entry && readable(entry,0x2a8)){
            char nested[256];
            const int length=std::snprintf(nested,sizeof nested,"%s%s#%d",path,*path?"/":"",index);
            if(length>0 && size_t(length)<sizeof nested){
                if(backdrop_background(entry)){
                    --budget;
                    set_backdrop(id,nested,0,entry,1.f,motion,now);
                }
                attach_opening_children(id,entry,nested,motion,now,depth+1,budget);
            }
        }
        node=field<Ptr>(node,0);
    }
}
bool reveal_backdrop(int id){
    if(!aion2_atlas::active)return false;
    const auto* motion=std::find_if(std::begin(aion2_opening_motions),std::end(aion2_opening_motions),
                                   [id](const OpeningMotion& item){return item.id==id;});
    if(motion==std::end(aion2_opening_motions))return false;
    Ptr target=dialog(id);
    if(!shown(target))return false;
    const char* name=method<const char*(*)(Ptr)>(target,0xa8)(target);
    if(!name || std::strcmp(name,motion->name))return false;
    const ULONGLONG now=GetTickCount64();
    expire_opening_motions(now);
    int slot=-1;
    for(int i=0;i<active_opening_count;++i){
        if(active_openings[i].id==id){slot=i;break;}
    }
    if(slot<0 && active_opening_count<OPENING_LIMIT)slot=active_opening_count++;
    if(slot>=0)active_openings[slot]=ActiveOpening{id,target,motion,now};
    const bool root_ok=set_backdrop(id,"",0,target,1.f,motion,now);
    int budget=128;
    attach_opening_children(id,target,"",motion,now,0,budget);
    return root_ok;
}
void clear_opening_motions(){
    active_opening_count=0;
    for(int i=0;i<backdrop_count;++i){
        if(backdrops[i].opening){
            backdrops[i].opening=nullptr;
            if(backdrops[i].alpha==1.f)opening_prune_needed=true;
        }
    }
    if(opening_prune_needed){opening_prune_needed=false;prune_backdrops();}
}
bool backdrop(int id,const char* path,int type,float alpha,int depth,int& budget,bool recursive=false){
    Ptr target=pin_target(id,path,type);
    if(!target || depth>24 || --budget<0 || !readable(target,0x2a8))return false;
    int native_type=method<int(*)(Ptr)>(target,0x10)(target);
    if(native_type==FLYGAUGE || native_type==BUTTON || (native_type==GAUGE && !backdrop_background(target)))return false;
    if(!set_backdrop(id,path,type,target,alpha))return false;
    if(!recursive)return true;
    Ptr head=field<Ptr>(target,0x2a0);
    if(!head || !readable(head,0x18))return true;
    Ptr node=field<Ptr>(head,0);
    for(int index=1;node && node!=head;++index){
        if(index>512 || !readable(node,0x18))return false;
        Ptr entry=field<Ptr>(node,0x10);
        if(entry && backdrop_background(entry)){
            char nested[256];
            int length=std::snprintf(nested,sizeof nested,"%s%s#%d",path,*path?"/":"",index);
            if(length<0 || size_t(length)>=sizeof nested || !backdrop(id,nested,0,alpha,depth+1,budget,true))return false;
        }
        node=field<Ptr>(node,0);
    }
    return node==head;
}
