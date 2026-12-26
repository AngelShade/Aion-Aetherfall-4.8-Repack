// Scalar reveal tracks extracted from donor WidgetAnimation float channels.
struct OpeningMotion { int id; const char* name; float duration_ms, start_slope, end_slope; };
#include "aion2_window_motion_catalog.h"

float opening_motion_alpha(const OpeningMotion& curve,float elapsed_ms){
    if(elapsed_ms<=0)return 0;
    if(elapsed_ms>=curve.duration_ms)return 1;
    const float t=elapsed_ms/curve.duration_ms;
    const float t2=t*t;
    const float t3=t2*t;
    return std::clamp(-2*t3+3*t2+(t3-2*t2+t)*curve.start_slope+(t3-t2)*curve.end_slope,0.f,1.f);
}
