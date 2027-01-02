// Awesomium 1.6.3 cannot negotiate current public TLS. Its existing resource
// callback adds a secret header to admitted, session-bound browser requests.
// Four process-lifetime workers translate only those requests to WinHTTP; no
// browser/UI callback performs socket, DNS or TLS I/O.
#pragma once
#include <winsock2.h>
#include <ws2tcpip.h>
#include <bcrypt.h>
#include <atomic>
#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>
#include "../shared/web_endpoint.h"
#include "pinned_tls.h"
#pragma comment(lib,"ws2_32.lib")
#pragma comment(lib,"bcrypt.lib")
namespace web_relay {
constexpr size_t max_headers=32768,max_body=1024*1024,max_response=16*1024*1024;
constexpr char capability_header[]="X-Aetherfall-Relay";
struct State {
    aetherfall_web::Endpoint endpoint;
    std::string session,secret,origin,authority;
    std::atomic<SOCKET> listener{INVALID_SOCKET};
    std::mutex listener_mutex;
    std::atomic<bool> active{true};
    ~State(){auto socket=listener.exchange(INVALID_SOCKET);if(socket!=INVALID_SOCKET)closesocket(socket);}
};
using Snapshot=std::shared_ptr<State>;
using SessionValidator=bool(*)(const char*,const aetherfall_web::Endpoint&);
inline std::atomic<SessionValidator> validate_session{nullptr};
inline bool session_valid(const Snapshot& state){auto validate=validate_session.load();return state&&state->active&&validate&&validate(state->session.c_str(),state->endpoint);}
struct Internet {HINTERNET value=nullptr;~Internet(){if(value)WinHttpCloseHandle(value);}operator HINTERNET()const{return value;}};
struct Socket {SOCKET value=INVALID_SOCKET;~Socket(){if(value!=INVALID_SOCKET)closesocket(value);}};
inline std::string lower(std::string value){for(char& c:value)if(c>='A'&&c<='Z')c+=32;return value;}
inline std::string trim(const std::string& value){auto first=value.find_first_not_of(" \t"),last=value.find_last_not_of(" \t");return first==std::string::npos?std::string{}:value.substr(first,last-first+1);}
inline std::string form_session(const std::string& form){
    std::string found;for(size_t start=0;start<form.size();){auto end=form.find('&',start);auto field=form.substr(start,end==std::string::npos?end:end-start);auto equals=field.find('=');
        if(field.substr(0,equals)=="session_id"){if(!found.empty()||equals==std::string::npos)return "!";found=field.substr(equals+1);if(found.size()!=32)return "!";for(char c:found)if(!((c>='0'&&c<='9')||(c>='a'&&c<='f')))return "!";}
        if(end==std::string::npos)break;start=end+1;}
    return found;
}
struct Response {int status=0;std::string body,headers;};
inline bool unsigned_number(const std::string& value,size_t maximum,size_t& out,int base=10){
    if(value.empty())return false;out=0;for(char c:value){int v=c>='0'&&c<='9'?c-'0':base==16&&c>='a'&&c<='f'?c-'a'+10:base==16&&c>='A'&&c<='F'?c-'A'+10:-1;
        if(v<0||v>=base||out>(maximum-size_t(v))/size_t(base))return false;out=out*size_t(base)+size_t(v);}return out<=maximum;
}
inline bool parse_response(const std::string& raw,bool head,Response& out){
    auto split=raw.find("\r\n\r\n"),line=raw.find("\r\n");if(split==std::string::npos||split>max_headers||line==std::string::npos||line>split)return false;
    auto status=raw.substr(0,line);if(status.size()<12||(status.compare(0,9,"HTTP/1.1 ")&&status.compare(0,9,"HTTP/1.0 ")))return false;
    size_t code=0;if(!unsigned_number(status.substr(9,3),599,code)||code<200||(status.size()>12&&status[12]!=' '))return false;out.status=int(code);
    std::map<std::string,std::string> headers;
    for(size_t offset=line+2;offset<split;){auto end=raw.find("\r\n",offset),colon=raw.find(':',offset);if(end==std::string::npos||colon==std::string::npos||colon>=end||colon==offset)return false;
        auto name=lower(raw.substr(offset,colon-offset)),value=trim(raw.substr(colon+1,end-colon-1));for(unsigned char c:name)if(!((c>='a'&&c<='z')||(c>='0'&&c<='9')||c=='-'))return false;
        for(unsigned char c:value)if(c<32&&c!='\t')return false;if(!headers.emplace(name,value).second)return false;offset=end+2;}
    auto get=[&](const char* name){auto i=headers.find(name);return i==headers.end()?std::string{}:i->second;};
    for(const char* name:{"content-type","cache-control","etag","last-modified","content-range","accept-ranges"}){auto value=get(name);if(!value.empty())out.headers+=std::string(name)+": "+value+"\r\n";}
    if(!get("content-encoding").empty()&&lower(get("content-encoding"))!="identity")return false;
    auto body=raw.substr(split+4),encoding=lower(get("transfer-encoding")),length=get("content-length");
    if(head||code==204||code==304)return body.empty();
    if(!encoding.empty()){
        if(encoding!="chunked"||!length.empty())return false;
        size_t offset=0;for(;;){auto end=body.find("\r\n",offset);if(end==std::string::npos||end-offset>128)return false;auto size_text=body.substr(offset,end-offset);auto extension=size_text.find(';');if(extension!=std::string::npos)size_text.resize(extension);
            size_t size=0;if(!unsigned_number(size_text,max_response,size,16))return false;offset=end+2;
            if(!size){auto rest=body.substr(offset);if(rest=="\r\n")return true;auto trailers=rest.find("\r\n\r\n");return trailers!=std::string::npos&&trailers+4==rest.size()&&rest.size()<=max_headers;}
            if(size>max_response-out.body.size()||size>body.size()-offset||body.size()-offset-size<2||body.compare(offset+size,2,"\r\n"))return false;
            out.body.append(body,offset,size);offset+=size+2;}
    }
    if(!length.empty()){size_t size=0;if(!unsigned_number(length,max_response,size)||body.size()!=size)return false;}
    if(body.size()>max_response)return false;out.body=std::move(body);return true;
}
inline bool path_allowed(const std::string& target){
    if(target.empty() || target.size()>8192 || target[0]!='/' || !aetherfall_web::private_path(target))return false;
    auto end=target.find('?');auto path=target.substr(0,end);
    // Reject normalization ambiguity before the upstream server sees a path.
    for(size_t i=0;i<path.size();++i){unsigned char c=path[i];if(c<=32 || c>=127 || c=='\\' || c=='#')return false;
        if(c=='%'){if(i+2>=path.size())return false;auto hex=[](char x){return x>='0'&&x<='9'?x-'0':x>='a'&&x<='f'?x-'a'+10:x>='A'&&x<='F'?x-'A'+10:-1;};
            int a=hex(path[i+1]),b=hex(path[i+2]);if(a<0||b<0)return false;int decoded=a*16+b;if(decoded=='.'||decoded=='/'||decoded=='\\'||decoded=='%'||decoded<33)return false;i+=2;}}
    for(size_t start=0;start<path.size();){auto stop=path.find('/',start);auto part=path.substr(start,stop==std::string::npos?stop:stop-start);if(part=="."||part=="..")return false;if(stop==std::string::npos)break;start=stop+1;}
    return target.find_first_of("\r\n\0",0,3)==std::string::npos;
}
inline bool same_origin(const std::string& url,const State& state){return url==state.origin || (url.size()>state.origin.size() && url.compare(0,state.origin.size(),state.origin)==0 && url[state.origin.size()]=='/');}
inline bool send_all(SOCKET socket,const char* data,size_t size){while(size){int sent=send(socket,data,int((std::min)(size,size_t(65536))),0);if(sent<=0)return false;data+=sent;size-=sent;}return true;}
inline void reply(SOCKET socket,int status,const std::string& body,const std::string& headers="Content-Type: application/json; charset=utf-8\r\n",bool head=false){
    auto bytes="HTTP/1.1 "+std::to_string(status)+" Relay\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n"+headers+"Content-Length: "+std::to_string(body.size())+"\r\n\r\n";
    if(send_all(socket,bytes.data(),bytes.size())&&!head)send_all(socket,body.data(),body.size());
}
inline void failure(SOCKET socket,int status,const char* message){reply(socket,status,aetherfall_web::error_json(message),"Content-Type: application/json; charset=utf-8\r\nCache-Control: no-store\r\n");}
inline std::string header(HINTERNET request,const wchar_t* name){
    DWORD size=0;WinHttpQueryHeaders(request,WINHTTP_QUERY_CUSTOM,name,nullptr,&size,WINHTTP_NO_HEADER_INDEX);
    if(GetLastError()!=ERROR_INSUFFICIENT_BUFFER || size>max_headers)return {};
    std::wstring value(size/sizeof(wchar_t),L'\0');if(!WinHttpQueryHeaders(request,WINHTTP_QUERY_CUSTOM,name,value.data(),&size,WINHTTP_NO_HEADER_INDEX))return {};
    value.resize(size/sizeof(wchar_t));return aetherfall_web::utf8(value);
}
inline void serve(SOCKET client,const Snapshot& state){
    DWORD timeout=5000;if(setsockopt(client,SOL_SOCKET,SO_RCVTIMEO,reinterpret_cast<char*>(&timeout),sizeof timeout)||setsockopt(client,SOL_SOCKET,SO_SNDTIMEO,reinterpret_cast<char*>(&timeout),sizeof timeout))return;
    const auto deadline=GetTickCount64()+20000;
    std::string bytes;char block[8192];size_t split=std::string::npos;
    while((split=bytes.find("\r\n\r\n"))==std::string::npos){
        if(bytes.size()>=max_headers || !state->active || GetTickCount64()>deadline){failure(client,413,"The window request exceeded its limit.");return;}
        int got=recv(client,block,sizeof block,0);if(got<=0)return;bytes.append(block,got);
    }
    if(split>max_headers){failure(client,413,"The window request exceeded its limit.");return;}
    auto line_end=bytes.find("\r\n"),first=bytes.find(' '),second=bytes.find(' ',first==std::string::npos?first:first+1);
    if(first==std::string::npos||second==std::string::npos||second>line_end){failure(client,400,"Invalid window request.");return;}
    auto method=bytes.substr(0,first),target=bytes.substr(first+1,second-first-1),version=bytes.substr(second+1,line_end-second-1);
    if((method!="GET"&&method!="HEAD"&&method!="POST") || (version!="HTTP/1.1"&&version!="HTTP/1.0") || !path_allowed(target)){failure(client,403,"This window route is unavailable.");return;}
    std::map<std::string,std::string> headers;
    for(size_t offset=line_end+2;offset<split;){auto end=bytes.find("\r\n",offset),colon=bytes.find(':',offset);
        if(end==std::string::npos||colon==std::string::npos||colon>=end||colon==offset){failure(client,400,"Invalid window headers.");return;}
        auto name=lower(bytes.substr(offset,colon-offset)),value=trim(bytes.substr(colon+1,end-colon-1));
        for(unsigned char c:name)if(!((c>='a'&&c<='z')||(c>='0'&&c<='9')||c=='-')){failure(client,400,"Invalid window headers.");return;}
        for(unsigned char c:value)if(c<32&&c!='\t'){failure(client,400,"Invalid window headers.");return;}
        if(!headers.emplace(name,value).second){failure(client,400,"Duplicate window headers.");return;}offset=end+2;
    }
    auto get=[&](const char* name){auto i=headers.find(name);return i==headers.end()?std::string{}:i->second;};
    // Host rejects DNS rebinding; the unguessable native-only header rejects
    // unrelated localhost pages and requests that bypass the admitted WebView.
    if(!session_valid(state) || get("host")!=state->authority ||
       (!get("origin").empty()&&get("origin")!=state->origin) || (!get("referer").empty()&&!same_origin(get("referer"),*state))){failure(client,403,"This window belongs to an earlier connection. Reopen it from Additional Functions.");return;}
    if(headers.count("transfer-encoding") || headers.count("expect")){failure(client,400,"Unsupported window upload.");return;}
    size_t length=0;auto content_length=get("content-length");
    if(!content_length.empty()){for(char c:content_length){if(c<'0'||c>'9'||length>max_body/10){failure(client,413,"The window upload exceeded its limit.");return;}length=length*10+size_t(c-'0');}}
    if(length>max_body || (method!="POST"&&length)){failure(client,413,"The window upload exceeded its limit.");return;}
    auto body=bytes.substr(split+4);if(body.size()>length){failure(client,400,"Invalid window upload length.");return;}
    while(body.size()<length){if(!state->active||GetTickCount64()>deadline){failure(client,408,"The window upload timed out.");return;}int got=recv(client,block,int((std::min)(sizeof block,length-body.size())),0);if(got<=0)return;body.append(block,got);}
    bool browser=get("x-aetherfall-relay")==state->secret;
    auto question=target.find('?');auto query_session=question==std::string::npos?std::string{}:form_session(target.substr(question+1));
    auto content_type=lower(get("content-type"));bool form=content_type=="application/x-www-form-urlencoded"||content_type.rfind("application/x-www-form-urlencoded;",0)==0;
    auto body_session=form?form_session(body):std::string{};
    bool native=!browser&&!state->endpoint.pin.empty()&&(query_session==state->session||body_session==state->session)&&
        (query_session.empty()||query_session==state->session)&&(body_session.empty()||body_session==state->session);
    if(!browser&&!native){failure(client,403,"This window belongs to an earlier connection. Reopen it from Additional Functions.");return;}
    if(target.rfind("/journey",0)==0 && !(state->endpoint.flags&1)){failure(client,403,"Choose Your Journey is available only to this server's local game client.");return;}
    if(!state->endpoint.pin.empty()){
        std::string authority=aetherfall_web::utf8(state->endpoint.host)+":"+std::to_string(state->endpoint.port);
        std::string upstream=method+" "+target+" HTTP/1.1\r\nHost: "+authority+"\r\nConnection: close\r\nAccept-Encoding: identity\r\nUser-Agent: Aetherfall-Window/1.0\r\n";
        for(const char* name:{"accept","accept-language","content-type","range","if-none-match","if-modified-since"}){auto value=get(name);if(!value.empty())upstream+=std::string(name)+": "+value+"\r\n";}
        if(!get("origin").empty())upstream+="Origin: "+aetherfall_web::utf8(state->endpoint.origin)+"\r\n";
        if(!get("referer").empty())upstream+="Referer: "+aetherfall_web::utf8(state->endpoint.origin)+get("referer").substr(state->origin.size())+"\r\n";
        auto bare=target.substr(0,question);
        if(native&&method=="POST"&&get("x-aetherfall-native")=="1"&&(bare=="/market/companions/interact"||bare=="/market/companions/help/action"))upstream+="X-Aetherfall-Native: 1\r\n";
        if(method=="POST")upstream+="Content-Length: "+std::to_string(body.size())+"\r\n";
        upstream+="\r\n";upstream+=body;std::string raw,error;Response response;
        if(!session_valid(state)||!pinned_exchange(aetherfall_web::utf8(state->endpoint.host),state->endpoint.port,state->endpoint.pin,upstream,raw,error)){
            failure(client,502,"The secure server window connection failed. Check the server address and certificate, then reopen this window.");return;}
        if(!parse_response(raw,method=="HEAD",response)){failure(client,502,"The server returned an invalid window response.");return;}
        if(response.status>=300&&response.status<400&&response.status!=304){failure(client,502,"The server redirected this window. Configure its public window address directly.");return;}
        if(!session_valid(state)){failure(client,403,"This window belongs to an earlier connection. Reopen it from Additional Functions.");return;}
        reply(client,response.status,response.body,response.headers,method=="HEAD");return;
    }
    // No browser-controlled host, proxy, cookies, redirect, TLS exception or
    // native-action header can cross this boundary.
    Internet session{WinHttpOpen(L"Aetherfall-Window/1.0",WINHTTP_ACCESS_TYPE_NO_PROXY,WINHTTP_NO_PROXY_NAME,WINHTTP_NO_PROXY_BYPASS,0)};
    if(!session){failure(client,502,"The server window connection could not be opened.");return;}
    if(!WinHttpSetTimeouts(session,4000,4000,5000,5000)){failure(client,502,"The server window connection could not be opened.");return;}
    Internet connection{aetherfall_web::connect(session,state->endpoint)};
    auto verb=aetherfall_web::wide(method),path=aetherfall_web::wide(target);
    Internet request{connection?aetherfall_web::request(connection,state->endpoint,verb.c_str(),path.c_str()):nullptr};
    if(!request){failure(client,502,"The server window connection could not be opened.");return;}
    DWORD disable=WINHTTP_DISABLE_REDIRECTS|WINHTTP_DISABLE_COOKIES;if(!WinHttpSetOption(request,WINHTTP_OPTION_DISABLE_FEATURE,&disable,sizeof disable)){failure(client,502,"The server window connection could not be opened.");return;}
    std::wstring extra=L"Accept-Encoding: identity\r\n";
    for(const char* name:{"accept","accept-language","content-type","range","if-none-match","if-modified-since"}){auto value=get(name);if(!value.empty())extra+=aetherfall_web::wide(std::string(name)+": "+value+"\r\n");}
    if(!get("origin").empty())extra+=L"Origin: "+state->endpoint.origin+L"\r\n";
    if(!get("referer").empty())extra+=L"Referer: "+state->endpoint.origin+aetherfall_web::wide(get("referer").substr(state->origin.size()))+L"\r\n";
    if(!session_valid(state) || !WinHttpSendRequest(request,extra.c_str(),DWORD(extra.size()),body.empty()?WINHTTP_NO_REQUEST_DATA:body.data(),DWORD(body.size()),DWORD(body.size()),0) || !WinHttpReceiveResponse(request,nullptr)){
        failure(client,502,"The secure server window connection failed. Check the server address and certificate, then reopen this window.");return;}
    DWORD status=0,size=sizeof status;if(!WinHttpQueryHeaders(request,WINHTTP_QUERY_STATUS_CODE|WINHTTP_QUERY_FLAG_NUMBER,WINHTTP_HEADER_NAME_BY_INDEX,&status,&size,WINHTTP_NO_HEADER_INDEX)||status<200||status>599){failure(client,502,"The server returned an invalid window response.");return;}
    if(status>=300&&status<400&&status!=304){failure(client,502,"The server redirected this window. Configure its public window address directly.");return;}
    std::string response;
    if(method!="HEAD")for(;;){DWORD got=0;if(!state->active || GetTickCount64()>deadline || !WinHttpReadData(request,block,sizeof block,&got)){failure(client,502,"The server window response was interrupted.");return;}if(!got)break;if(response.size()+got>max_response){failure(client,502,"The server window response exceeded its limit.");return;}response.append(block,got);}
    std::string returned;
    for(const wchar_t* name:{L"Content-Type",L"Cache-Control",L"ETag",L"Last-Modified",L"Content-Range",L"Accept-Ranges"}){auto value=header(request,name);if(!value.empty()&&value.find_first_of("\r\n")==std::string::npos)returned+=aetherfall_web::utf8(name)+": "+value+"\r\n";}
    if(!session_valid(state)){failure(client,403,"This window belongs to an earlier connection. Reopen it from Additional Functions.");return;}
    reply(client,int(status),response,returned,method=="HEAD");
}
class Manager {
    std::mutex mutex;
    std::condition_variable changed;
    Snapshot desired,current;
    uint64_t revision=0;
    void supervise(){
        WSADATA data{};if(WSAStartup(MAKEWORD(2,2),&data))return;
        uint64_t observed=0;
        for(;;){Snapshot next,old;{
            std::unique_lock<std::mutex> lock(mutex);changed.wait(lock,[&]{return revision!=observed;});observed=revision;next=desired;old=std::move(current);
        }
        // Close only on a background worker; callbacks invalidate by atomic flag.
        if(old){std::lock_guard<std::mutex> lock(old->listener_mutex);auto socket=old->listener.exchange(INVALID_SOCKET);if(socket!=INVALID_SOCKET)closesocket(socket);}
        if(!next)continue;
        unsigned char random[32];if(BCryptGenRandom(nullptr,random,sizeof random,BCRYPT_USE_SYSTEM_PREFERRED_RNG)<0)continue;
        constexpr char hex[]="0123456789abcdef";for(unsigned char c:random){next->secret+=hex[c>>4];next->secret+=hex[c&15];}
        Socket listener{socket(AF_INET,SOCK_STREAM,IPPROTO_TCP)};if(listener.value==INVALID_SOCKET)continue;
        BOOL exclusive=TRUE;if(setsockopt(listener.value,SOL_SOCKET,SO_EXCLUSIVEADDRUSE,reinterpret_cast<char*>(&exclusive),sizeof exclusive))continue;
        sockaddr_in address{};address.sin_family=AF_INET;address.sin_addr.s_addr=htonl(INADDR_LOOPBACK);address.sin_port=0;
        if(bind(listener.value,reinterpret_cast<sockaddr*>(&address),sizeof address)||listen(listener.value,8))continue;
        int length=sizeof address;if(getsockname(listener.value,reinterpret_cast<sockaddr*>(&address),&length))continue;
        u_long nonblocking=1;if(ioctlsocket(listener.value,FIONBIO,&nonblocking))continue;
        next->authority="127.0.0.1:"+std::to_string(ntohs(address.sin_port));next->origin="http://"+next->authority;
        {std::lock_guard<std::mutex> lock(mutex);if(desired!=next||!next->active)continue;next->listener=listener.value;listener.value=INVALID_SOCKET;current=next;}
        changed.notify_all();}
    }
    void worker(){
        for(;;){auto state=snapshot();if(!state){std::unique_lock<std::mutex> lock(mutex);changed.wait_for(lock,std::chrono::milliseconds(200));continue;}
            Socket client;
            {std::lock_guard<std::mutex> lock(state->listener_mutex);auto listener=state->listener.load();if(listener==INVALID_SOCKET||!state->active)continue;
                fd_set sockets;FD_ZERO(&sockets);FD_SET(listener,&sockets);timeval timeout{0,200000};if(select(0,&sockets,nullptr,nullptr,&timeout)<=0||!state->active)continue;
                client.value=accept(listener,nullptr,nullptr);}
            if(client.value==INVALID_SOCKET)continue;u_long blocking=0;ioctlsocket(client.value,FIONBIO,&blocking);
            try{serve(client.value,state);}catch(...){failure(client.value,502,"The server window connection failed. Reopen this window.");}
        }
    }
public:
    Manager(){std::thread([this]{supervise();}).detach();for(int i=0;i<4;++i)std::thread([this]{worker();}).detach();}
    Snapshot snapshot(const char* expected=nullptr){std::lock_guard<std::mutex> lock(mutex);return current&&current->active&&(!expected||current->session==expected)?current:Snapshot{};}
    void configure(const aetherfall_web::Endpoint& endpoint,const std::string& session){
        std::lock_guard<std::mutex> lock(mutex);
        bool enabled=endpoint.valid&&endpoint.secure&&session.size()==32;
        if(enabled&&desired&&desired->active&&desired->session==session&&desired->endpoint.origin==endpoint.origin&&desired->endpoint.pin==endpoint.pin&&desired->endpoint.flags==endpoint.flags)return;
        if(!enabled&&!desired)return;
        if(desired)desired->active=false;if(current)current->active=false;desired.reset();
        if(enabled){desired=std::make_shared<State>();desired->endpoint=endpoint;desired->session=session;}
        ++revision;changed.notify_all();
    }
};
// The bridge is a permanent Game.dll import. Its fixed five background threads
// last for the process; session sockets and in-flight grants retire on logout.
inline Manager& manager(){static auto* value=new Manager;return *value;}
}
