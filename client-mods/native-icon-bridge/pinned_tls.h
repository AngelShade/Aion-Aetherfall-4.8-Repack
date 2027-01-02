// Private server-window HTTPS. Trust is scoped to this one SSPI context and the
// exact leaf fingerprint received over the authenticated game session. No trust
// store, proxy, DNS, HTTP parsing or Windows certificate-policy changes occur.
#pragma once
#ifndef SECURITY_WIN32
#define SECURITY_WIN32
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <security.h>
#include <schannel.h>
#include <wincrypt.h>
#include <bcrypt.h>
#include <algorithm>
#include <array>
#include <cstring>
#include <string>
#include <vector>
#pragma comment(lib,"ws2_32.lib")
#pragma comment(lib,"secur32.lib")
#pragma comment(lib,"crypt32.lib")

namespace web_relay {
namespace pinned_tls_detail {
constexpr size_t request_limit=1024*1024+32768;
constexpr size_t response_limit=16*1024*1024+128*1024;
constexpr size_t record_limit=256*1024;
constexpr ULONGLONG total_ms=20000,operation_ms=5000;
struct Socket {
    SOCKET value=INVALID_SOCKET;
    ~Socket(){if(value!=INVALID_SOCKET)closesocket(value);}
    Socket()=default;Socket(const Socket&)=delete;Socket& operator=(const Socket&)=delete;
};
struct Context {
    CredHandle credentials;CtxtHandle context;
    Context(){SecInvalidateHandle(&credentials);SecInvalidateHandle(&context);}
    ~Context(){if(SecIsValidHandle(&context))DeleteSecurityContext(&context);if(SecIsValidHandle(&credentials))FreeCredentialsHandle(&credentials);}
    Context(const Context&)=delete;Context& operator=(const Context&)=delete;
};
struct Token {void* value=nullptr;~Token(){if(value)FreeContextBuffer(value);}};
struct Certificate {PCCERT_CONTEXT value=nullptr;~Certificate(){if(value)CertFreeCertificateContext(value);}};
struct Decoded {void* value=nullptr;~Decoded(){if(value)LocalFree(value);}};
inline bool fail(std::string& error,const char* text){error=text;return false;}
inline bool expired(ULONGLONG deadline){return GetTickCount64()>=deadline;}
inline bool wait_socket(SOCKET socket,bool writing,ULONGLONG deadline,std::string& error){
    auto now=GetTickCount64();if(now>=deadline)return fail(error,"The secure window connection timed out.");
    ULONGLONG remaining=(std::min)(deadline-now,operation_ms);
    timeval timeout{};timeout.tv_sec=static_cast<long>(remaining/1000);timeout.tv_usec=static_cast<long>((remaining%1000)*1000);
    fd_set ready,errors;FD_ZERO(&ready);FD_ZERO(&errors);FD_SET(socket,&ready);FD_SET(socket,&errors);
    int status=select(0,writing?nullptr:&ready,writing?&ready:nullptr,&errors,&timeout);
    if(status<=0)return fail(error,status==0?"The secure window connection timed out.":"The secure window socket failed.");
    if(FD_ISSET(socket,&errors))return fail(error,"The secure window socket failed.");
    return true;
}
inline bool send_bytes(SOCKET socket,const char* bytes,size_t size,ULONGLONG deadline,std::string& error){
    const auto operation_deadline=(std::min)(deadline,GetTickCount64()+operation_ms);
    while(size){
        if(!wait_socket(socket,true,operation_deadline,error))return false;
        int sent=send(socket,bytes,static_cast<int>((std::min)(size,size_t(65536))),0);
        if(sent==SOCKET_ERROR && WSAGetLastError()==WSAEWOULDBLOCK)continue;
        if(sent<=0)return fail(error,"The secure window send failed.");
        bytes+=sent;size-=static_cast<size_t>(sent);
    }
    return true;
}
inline bool receive(SOCKET socket,std::vector<char>& bytes,ULONGLONG deadline,std::string& error){
    if(bytes.size()>=record_limit)return fail(error,"The secure window TLS record exceeded its limit.");
    const auto operation_deadline=(std::min)(deadline,GetTickCount64()+operation_ms);
    for(;;){
        if(!wait_socket(socket,false,operation_deadline,error))return false;
        char block[16384];int got=recv(socket,block,static_cast<int>((std::min)(sizeof block,record_limit-bytes.size())),0);
        if(got==SOCKET_ERROR && WSAGetLastError()==WSAEWOULDBLOCK)continue;
        if(got<=0)return fail(error,"The secure window connection closed before its TLS shutdown.");
        bytes.insert(bytes.end(),block,block+got);return true;
    }
}
inline bool retain_extra(std::vector<char>& bytes,const SecBuffer* buffers,size_t count,std::string& error){
    size_t extra=0;
    for(size_t i=0;i<count;++i)if(buffers[i].BufferType==SECBUFFER_EXTRA){
        if(extra || buffers[i].cbBuffer>bytes.size())return fail(error,"The secure window TLS buffers were invalid.");
        extra=buffers[i].cbBuffer;
    }
    if(extra)bytes.erase(bytes.begin(),bytes.end()-static_cast<std::ptrdiff_t>(extra));else bytes.clear();
    return true;
}
inline bool certificate_valid(Context& context,const IN_ADDR& address,const std::array<unsigned char,32>& expected,std::string& error){
    Certificate certificate;
    if(QueryContextAttributesW(&context.context,SECPKG_ATTR_REMOTE_CERT_CONTEXT,&certificate.value)!=SEC_E_OK || !certificate.value || !certificate.value->pCertInfo)
        return fail(error,"The secure window did not provide its certificate.");
    unsigned char actual[32]{};DWORD size=sizeof actual;
    if(!CryptHashCertificate2(BCRYPT_SHA256_ALGORITHM,0,nullptr,certificate.value->pbCertEncoded,certificate.value->cbCertEncoded,actual,&size) || size!=sizeof actual)
        return fail(error,"The secure window certificate fingerprint could not be checked.");
    unsigned char difference=0;for(size_t i=0;i<expected.size();++i)difference|=static_cast<unsigned char>(actual[i]^expected[i]);
    if(difference)return fail(error,"The secure window certificate does not match this game session. Reconnect to the server.");
    if(CertVerifyTimeValidity(nullptr,certificate.value->pCertInfo)!=0)return fail(error,"The secure window certificate is expired or not yet valid. Check the server and PC clocks.");
    auto info=certificate.value->pCertInfo;
    auto san=CertFindExtension(szOID_SUBJECT_ALT_NAME2,info->cExtension,info->rgExtension);
    Decoded names;size=0;
    if(!san || !CryptDecodeObjectEx(X509_ASN_ENCODING,X509_ALTERNATE_NAME,san->Value.pbData,san->Value.cbData,CRYPT_DECODE_ALLOC_FLAG,nullptr,&names.value,&size))
        return fail(error,"The secure window certificate has no valid IP address identity.");
    const auto alternate=static_cast<const CERT_ALT_NAME_INFO*>(names.value);bool matched=false;
    for(DWORD i=0;i<alternate->cAltEntry;++i){const auto& entry=alternate->rgAltEntry[i];
        if(entry.dwAltNameChoice==CERT_ALT_NAME_IP_ADDRESS && entry.IPAddress.cbData==sizeof address &&
           std::memcmp(entry.IPAddress.pbData,&address,sizeof address)==0)matched=true;
    }
    if(!matched)return fail(error,"The secure window certificate belongs to a different IP address.");
    auto extension=CertFindExtension(szOID_ENHANCED_KEY_USAGE,info->cExtension,info->rgExtension);
    Decoded usage;size=0;
    if(!extension || !CryptDecodeObjectEx(X509_ASN_ENCODING,X509_ENHANCED_KEY_USAGE,extension->Value.pbData,extension->Value.cbData,CRYPT_DECODE_ALLOC_FLAG,nullptr,&usage.value,&size))
        return fail(error,"The secure window certificate has no server authentication permission.");
    auto eku=static_cast<const CERT_ENHKEY_USAGE*>(usage.value);bool server_auth=false;
    for(DWORD i=0;i<eku->cUsageIdentifier;++i)if(std::strcmp(eku->rgpszUsageIdentifier[i],szOID_PKIX_KP_SERVER_AUTH)==0)server_auth=true;
    if(!server_auth)return fail(error,"The secure window certificate is not valid for server authentication.");
    SecPkgContext_ConnectionInfo connection{};
    if(QueryContextAttributesW(&context.context,SECPKG_ATTR_CONNECTION_INFO,&connection)!=SEC_E_OK || connection.dwProtocol!=SP_PROT_TLS1_2_CLIENT)
        return fail(error,"The secure window did not negotiate the required TLS 1.2 connection.");
    return true;
}
inline bool handshake(Context& context,SOCKET socket,const std::wstring& host,std::vector<char>& pending,ULONGLONG deadline,std::string& error){
    constexpr ULONG flags=ISC_REQ_ALLOCATE_MEMORY|ISC_REQ_STREAM|ISC_REQ_CONFIDENTIALITY|ISC_REQ_REPLAY_DETECT|ISC_REQ_SEQUENCE_DETECT|ISC_REQ_MANUAL_CRED_VALIDATION|ISC_REQ_USE_SUPPLIED_CREDS;
    bool first=true,need_read=false;
    for(unsigned int steps=0;steps<128;++steps){
        if(expired(deadline))return fail(error,"The secure window TLS handshake timed out.");
        if(need_read && !receive(socket,pending,deadline,error))return false;
        SecBuffer in[2]={{static_cast<ULONG>(pending.size()),SECBUFFER_TOKEN,pending.empty()?nullptr:pending.data()},{0,SECBUFFER_EMPTY,nullptr}};
        SecBufferDesc input{SECBUFFER_VERSION,2,in};
        SecBuffer out{0,SECBUFFER_TOKEN,nullptr};SecBufferDesc output{SECBUFFER_VERSION,1,&out};
        ULONG attributes=0;TimeStamp lifetime{};
        auto status=InitializeSecurityContextW(&context.credentials,first?nullptr:&context.context,const_cast<wchar_t*>(host.c_str()),flags,0,SECURITY_NATIVE_DREP,first?nullptr:&input,0,&context.context,&output,&attributes,&lifetime);
        Token token;token.value=out.pvBuffer;
        if(status==SEC_E_INCOMPLETE_MESSAGE){need_read=true;continue;}
        first=false;
        if(status!=SEC_E_OK && status!=SEC_I_CONTINUE_NEEDED)return fail(error,"The secure window TLS handshake was rejected.");
        if(out.cbBuffer && (!out.pvBuffer || !send_bytes(socket,static_cast<const char*>(out.pvBuffer),out.cbBuffer,deadline,error)))return false;
        if(!retain_extra(pending,in,2,error))return false;
        if(status==SEC_E_OK){
            if((attributes&(ISC_RET_CONFIDENTIALITY|ISC_RET_STREAM))!=(ISC_RET_CONFIDENTIALITY|ISC_RET_STREAM))return fail(error,"The secure window did not establish an encrypted stream.");
            return true;
        }
        need_read=pending.empty();
    }
    return fail(error,"The secure window TLS handshake exceeded its limit.");
}
inline bool send_request(Context& context,SOCKET socket,const std::string& request,ULONGLONG deadline,std::string& error){
    SecPkgContext_StreamSizes sizes{};
    if(QueryContextAttributesW(&context.context,SECPKG_ATTR_STREAM_SIZES,&sizes)!=SEC_E_OK || !sizes.cbMaximumMessage || sizes.cbMaximumMessage>65536 || sizes.cbHeader>65536 || sizes.cbTrailer>65536)
        return fail(error,"The secure window TLS stream sizes were invalid.");
    size_t offset=0;
    while(offset<request.size()){
        size_t count=(std::min)(request.size()-offset,static_cast<size_t>(sizes.cbMaximumMessage));
        std::vector<char> record(static_cast<size_t>(sizes.cbHeader)+count+sizes.cbTrailer);
        std::memcpy(record.data()+sizes.cbHeader,request.data()+offset,count);
        SecBuffer buffers[4]={{sizes.cbHeader,SECBUFFER_STREAM_HEADER,record.data()},{static_cast<ULONG>(count),SECBUFFER_DATA,record.data()+sizes.cbHeader},{sizes.cbTrailer,SECBUFFER_STREAM_TRAILER,record.data()+sizes.cbHeader+count},{0,SECBUFFER_EMPTY,nullptr}};
        SecBufferDesc message{SECBUFFER_VERSION,4,buffers};
        if(expired(deadline) || EncryptMessage(&context.context,0,&message,0)!=SEC_E_OK)return fail(error,"The secure window request could not be encrypted.");
        for(size_t i=0;i<3;++i)if(!send_bytes(socket,static_cast<const char*>(buffers[i].pvBuffer),buffers[i].cbBuffer,deadline,error))return false;
        offset+=count;
    }
    return true;
}
inline bool read_response(Context& context,SOCKET socket,std::vector<char>& pending,std::string& response,ULONGLONG deadline,std::string& error){
    unsigned int empty_records=0;
    for(;;){
        if(expired(deadline))return fail(error,"The secure window response timed out.");
        if(pending.empty() && !receive(socket,pending,deadline,error))return false;
        SecBuffer buffers[4]={{static_cast<ULONG>(pending.size()),SECBUFFER_DATA,pending.data()},{0,SECBUFFER_EMPTY,nullptr},{0,SECBUFFER_EMPTY,nullptr},{0,SECBUFFER_EMPTY,nullptr}};
        SecBufferDesc message{SECBUFFER_VERSION,4,buffers};
        auto status=DecryptMessage(&context.context,&message,0,nullptr);
        if(status==SEC_E_INCOMPLETE_MESSAGE){if(!receive(socket,pending,deadline,error))return false;continue;}
        if(status==SEC_I_CONTEXT_EXPIRED)return !response.empty() || fail(error,"The secure window returned no HTTP response.");
        if(status!=SEC_E_OK)return fail(error,status==SEC_I_RENEGOTIATE?"The secure window requested an unsupported TLS renegotiation.":"The secure window response failed TLS validation.");
        size_t plaintext=0;
        for(const auto& buffer:buffers)if(buffer.BufferType==SECBUFFER_DATA && buffer.cbBuffer){
            if(buffer.cbBuffer>response_limit-response.size())return fail(error,"The secure window response exceeded its limit.");
            response.append(static_cast<const char*>(buffer.pvBuffer),buffer.cbBuffer);plaintext+=buffer.cbBuffer;
        }
        if(!plaintext){if(++empty_records>128)return fail(error,"The secure window returned too many empty TLS records.");}else empty_records=0;
        if(!retain_extra(pending,buffers,4,error))return false;
    }
}
inline void shutdown(Context& context,SOCKET socket,const std::wstring& host,ULONGLONG deadline){
    if(expired(deadline))return;
    DWORD shutdown_token=SCHANNEL_SHUTDOWN;
    SecBuffer control{sizeof shutdown_token,SECBUFFER_TOKEN,&shutdown_token};SecBufferDesc input{SECBUFFER_VERSION,1,&control};
    if(ApplyControlToken(&context.context,&input)!=SEC_E_OK)return;
    SecBuffer buffer{0,SECBUFFER_TOKEN,nullptr};SecBufferDesc output{SECBUFFER_VERSION,1,&buffer};ULONG attributes=0;TimeStamp lifetime{};
    auto status=InitializeSecurityContextW(&context.credentials,&context.context,const_cast<wchar_t*>(host.c_str()),ISC_REQ_ALLOCATE_MEMORY|ISC_REQ_STREAM|ISC_REQ_CONFIDENTIALITY,0,SECURITY_NATIVE_DREP,nullptr,0,&context.context,&output,&attributes,&lifetime);
    Token token;token.value=buffer.pvBuffer;
    if((status==SEC_E_OK || status==SEC_I_CONTEXT_EXPIRED) && buffer.cbBuffer && buffer.pvBuffer){
        std::string ignored;send_bytes(socket,static_cast<const char*>(buffer.pvBuffer),buffer.cbBuffer,deadline,ignored);
    }
}
}

// Request assembly and response parsing belong to web_relay.h. This function
// accepts one bounded HTTP/1.1 request with Connection: close and returns raw
// decrypted HTTP only after the peer sends an authenticated TLS close_notify.
inline bool pinned_exchange(const std::string& numeric_ipv4,unsigned short port,const std::string& leaf_sha256_hex,const std::string& request,std::string& response,std::string& error){
    using namespace pinned_tls_detail;
    response.clear();error.clear();
    if(!port || numeric_ipv4.empty() || numeric_ipv4.size()>15 || numeric_ipv4.find('\0')!=std::string::npos || leaf_sha256_hex.size()!=64 || request.empty() || request.size()>request_limit)
        return fail(error,"The secure window connection parameters were invalid.");
    std::array<unsigned char,32> expected{};
    auto hex=[](char c){return c>='0'&&c<='9'?c-'0':c>='a'&&c<='f'?c-'a'+10:c>='A'&&c<='F'?c-'A'+10:-1;};
    for(size_t i=0;i<expected.size();++i){int hi=hex(leaf_sha256_hex[i*2]),lo=hex(leaf_sha256_hex[i*2+1]);if(hi<0||lo<0)return fail(error,"The secure window certificate fingerprint was invalid.");expected[i]=static_cast<unsigned char>((hi<<4)|lo);}
    sockaddr_in peer{};peer.sin_family=AF_INET;peer.sin_port=htons(port);
    if(inet_pton(AF_INET,numeric_ipv4.c_str(),&peer.sin_addr)!=1)return fail(error,"The secure window requires its exact IPv4 address.");
    auto deadline=GetTickCount64()+total_ms;
    Socket socket;socket.value=::socket(AF_INET,SOCK_STREAM,IPPROTO_TCP);
    if(socket.value==INVALID_SOCKET)return fail(error,"The secure window socket could not be created.");
    u_long nonblocking=1;if(ioctlsocket(socket.value,FIONBIO,&nonblocking))return fail(error,"The secure window socket could not be configured.");
    int connected=connect(socket.value,reinterpret_cast<const sockaddr*>(&peer),sizeof peer);
    if(connected==SOCKET_ERROR){
        if(WSAGetLastError()!=WSAEWOULDBLOCK)return fail(error,"The secure window server could not be reached.");
        if(!wait_socket(socket.value,true,(std::min)(deadline,GetTickCount64()+operation_ms),error))return false;
        int result=0,length=sizeof result;if(getsockopt(socket.value,SOL_SOCKET,SO_ERROR,reinterpret_cast<char*>(&result),&length) || result)return fail(error,"The secure window server could not be reached.");
    }
    Context context;SCHANNEL_CRED credentials{};credentials.dwVersion=SCHANNEL_CRED_VERSION;
    // TLS 1.2 is the minimum and selected wire protocol for the private Java
    // listener. Disable client certificates and automatic Windows trust.
    credentials.grbitEnabledProtocols=SP_PROT_TLS1_2_CLIENT;
    credentials.dwFlags=SCH_CRED_MANUAL_CRED_VALIDATION|SCH_CRED_NO_DEFAULT_CREDS|SCH_USE_STRONG_CRYPTO;
    credentials.dwSessionLifespan=1;
    TimeStamp lifetime{};
    if(AcquireCredentialsHandleW(nullptr,const_cast<wchar_t*>(UNISP_NAME_W),SECPKG_CRED_OUTBOUND,nullptr,&credentials,nullptr,nullptr,&context.credentials,&lifetime)!=SEC_E_OK)
        return fail(error,"Windows could not create the secure window TLS credentials.");
    std::vector<char> pending;std::wstring host(numeric_ipv4.begin(),numeric_ipv4.end());
    if(!handshake(context,socket.value,host,pending,deadline,error) || !certificate_valid(context,peer.sin_addr,expected,error))return false;
    // No HTTP byte, session token or request body is sent before every identity
    // check above passes. No alternate trust policy or transport is attempted.
    if(!send_request(context,socket.value,request,deadline,error))return false;
    std::string received;
    if(!read_response(context,socket.value,pending,received,deadline,error))return false;
    shutdown(context,socket.value,host,deadline);
    response=std::move(received);return true;
}
}
