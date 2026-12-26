// Offline checks for slash_names.h against the stock IsSlashCmd rules.
// cl /nologo /std:c++17 /EHsc /W4 /WX verify_slash_names.cpp && verify_slash_names.exe
#include <cstdio>
#include "slash_names.h"
using namespace slash_names;
int failures=0;
void check(bool value,const char* label){if(!value){++failures;std::printf("FAILED: %s\n",label);}}
int main(){
    const char list[]="/Companions\n/afui\n/seasonpass\n/.odd\n/Wardrobe";
    check(publish(list,sizeof list-1),"first list publishes");
    const List* first=current.load();
    check(first && first->names.size()==5,"every name kept");
    check(!publish(list,sizeof list-1),"an unchanged list is not replaced");
    check(current.load()==first,"the same list stays current");
    check(known(*first,"/companions"),"exact command");
    check(known(*first,"/COMPANIONS"),"line case ignored");
    check(known(*first,"/wardrobe"),"list case ignored");
    check(known(*first,"/seasonpass and arguments"),"arguments ignored");
    check(known(*first,"/afui\tx"),"tab ends the command");
    check(known(*first,"/.odd"),"dot in a command");
    check(!known(*first,"/say hello"),"native command falls through");
    check(!known(*first,"/companion"),"prefix does not match");
    check(!known(*first,"/companionsx"),"longer word does not match");
    check(!known(*first,"companions"),"line without a slash");
    check(!known(*first," /companions"),"pattern is anchored");
    check(!known(*first,"/"),"slash alone");
    check(!known(*first,"/ companions"),"space after the slash");
    check(!known(*first,""),"empty line");
    check(!known(*first,nullptr),"null line");
    std::string longest(500,'a');longest="/"+longest;
    check(!known(*first,longest.c_str()),"over-long command");
    check(!publish(nullptr,0),"nothing to publish");
    check(!publish("",0),"empty list ignored");
    check(current.load()==first,"ignored publishes keep the list");
    const char more[]="/afui\n\n/new\n";
    check(publish(more,sizeof more-1),"a changed list publishes");
    const List* second=current.load();
    check(second!=first && second->names.size()==2,"blank lines skipped");
    check(known(*second,"/new") && !known(*second,"/wardrobe"),"new list answers");
    check(known(*first,"/wardrobe"),"a replaced list stays readable");
    const int lua1=1,lua2=2,lua_cache=3,lua_other=4;
    check(matches_owner(*second,&lua_cache,"Cache"),"legacy 2-arg list matches any addon");
    check(publish(more,sizeof more-1,&lua1,"RelicCalc"),"same text republishes when owner changes from legacy");
    const List* owned1=current.load();
    check(owned1!=second && owned1->owner_L==&lua1 && owned1->owner_name=="reliccalc","owner fields stored lower-cased");
    check(matches_owner(*owned1,&lua1,"RelicCalc"),"exact lua_State matches");
    check(matches_owner(*owned1,&lua1,"RELICCALC"),"exact lua_State matches regardless of case");
    check(!matches_owner(*owned1,&lua_cache,"Cache"),"zombie Cache addon is rejected");
    check(!matches_owner(*owned1,&lua_other,"OtherPlugin"),"other plugin addon is rejected");
    check(matches_owner(*owned1,&lua2,"RelicCalc"),"post-relog new lua_State matches owner name");
    check(matches_owner(*owned1,&lua2,"reliccalc"),"post-relog owner name match is case-insensitive");
    check(!matches_owner(*owned1,&lua2,"RelicCalc2"),"prefix addon name does not match");
    check(matches_owner(*owned1,nullptr,"RelicCalc"),"null lua_State falls back to owner name");
    check(!matches_owner(*owned1,&lua2,nullptr),"null addon name with different lua_State is rejected");
    check(!publish(more,sizeof more-1,&lua1,"reliccalc"),"identical text and owner do not republish");
    check(current.load()==owned1,"unchanged owned list stays current");
    check(publish(more,sizeof more-1,&lua2,"RelicCalc"),"identical text republishes on relog with new lua_State");
    const List* owned2=current.load();
    check(owned2!=owned1 && owned2->owner_L==&lua2 && owned2->owner_name=="reliccalc","relog updates owner_L");
    check(matches_owner(*owned2,&lua2,"RelicCalc"),"relogged lua_State matches updated owner");
    check(!matches_owner(*owned2,&lua_cache,"Cache"),"zombie Cache still rejected after relog");
    check(publish(more,sizeof more-1,&lua1,nullptr),"owner_L with empty name republishes");
    const List* ptr_only=current.load();
    check(matches_owner(*ptr_only,&lua1,nullptr),"ptr-only matches exact lua_State");
    check(!matches_owner(*ptr_only,&lua2,"RelicCalc"),"ptr-only rejects mismatched lua_State");
    check(!matches_owner(*ptr_only,nullptr,"RelicCalc"),"ptr-only rejects null lua_State");
    std::printf(failures?"%d failed\n":"all passed\n",failures);
    return failures!=0;
}
