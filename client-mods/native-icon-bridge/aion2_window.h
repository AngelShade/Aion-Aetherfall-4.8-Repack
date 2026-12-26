#pragma once

#include <string>
#include <string_view>

namespace aion2_window {

inline bool themed_page(std::string_view url){
    constexpr std::string_view origin="http://127.0.0.1:8091";
    if(url.substr(0,origin.size())!=origin)return false;
    const auto query=url.find('?',origin.size());
    if(query==std::string_view::npos)return false;
    const auto path=url.substr(origin.size(),query-origin.size());
    if(path!="/market" && path!="/market/wardrobe" && path!="/market/companions" && path!="/journey")return false;
    constexpr std::string_view parameter="session_id=";
    const auto args=url.substr(query+1);
    if(args.substr(0,parameter.size())!=parameter)return false;
    const auto value=args.substr(parameter.size());
    const auto token=value.substr(0,value.find_first_of("&#"));
    if(token.size()!=32)return false;
    return token.find_first_not_of("0123456789abcdef")==std::string_view::npos;
}

inline std::string with_appearance(std::string url){
    const auto fragment=url.find('#');
    const auto end=fragment==std::string::npos?url.size():fragment;
    const auto qpos=url.find('?');
    if(qpos==std::string::npos || qpos>end){
        url.insert(end,"?appearance=aion2");
        return url;
    }
    const auto query=qpos+1;
    for(size_t start=query;start<end;){
        const auto sep=url.find('&',start);
        const auto stop=sep==std::string::npos || sep>end?end:sep;
        if(url.compare(start,11,"appearance=")==0){
            url.replace(start,stop-start,"appearance=aion2");
            return url;
        }
        if(stop==end)break;
        start=stop+1;
    }
    url.insert(end,query==end?"appearance=aion2":"&appearance=aion2");
    return url;
}

}

