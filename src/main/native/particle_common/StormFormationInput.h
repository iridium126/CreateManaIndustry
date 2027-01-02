#pragma once
#include "StormStep.h"
#include <stdexcept>

inline bool validShaft(const StormControl& op) {
    if(op.flags||op.span!=1||op.a.w<0.f)return false;
    if(op.b.w==0.f)return op.a.w<=128.f;
    return op.a.w<=512.f&&op.b.w>=1.f&&op.b.y>=1.f&&op.b.z>=1.f
        &&op.b.w-1.f+op.b.y*op.b.z<=CMI_RESOURCE_STORM_SHAFT_WORDS
        &&float(unsigned(op.b.y))==op.b.y&&float(unsigned(op.b.z))==op.b.z&&float(unsigned(op.b.w))==op.b.w;
}

inline bool formationCommand(StormControl op) {
    return op.op>=CMI_RESOURCE_STORM_CONTROL_FORMATION_STATE&&op.op<=CMI_RESOURCE_STORM_CONTROL_FORMATION_SEAT;
}

inline bool formationBodyCommand(StormControl op) {
    return op.op>=CMI_RESOURCE_STORM_CONTROL_FORMATION_STATE&&op.op<=CMI_RESOURCE_STORM_CONTROL_FORMATION_MOTION;
}

inline void validateFormationCommand(StormControl op) {
    switch(op.op) {
        case CMI_RESOURCE_STORM_CONTROL_FORMATION_STATE:
            if(!op.member&&op.flags<=CMI_RESOURCE_STORM_FORMATION_PAUSED&&op.a.w>=0.f&&op.a.w<=96.f)return;
            break;
        case CMI_RESOURCE_STORM_CONTROL_FORMATION_MOTION:
            if(op.b.w!=CMI_RESOURCE_STORM_FORMATION_CIRCULAR&&op.b.w!=CMI_RESOURCE_STORM_FORMATION_ASSEMBLY
               &&op.b.w!=CMI_RESOURCE_STORM_FORMATION_PROJECTED)break;
            [[fallthrough]];
        case CMI_RESOURCE_STORM_CONTROL_FORMATION_POSE:
            if(!op.member&&!op.flags)return;
            break;
        case CMI_RESOURCE_STORM_CONTROL_FORMATION_SEAT:
            if(op.flags==CMI_RESOURCE_STORM_FORMATION_RELEASE||op.flags==128u||op.flags==129u)return;
            if((op.flags&~119u)==0u&&((op.flags>>4)&3u)<=2u&&op.b.x>=1.f&&op.b.y>=0.f&&op.b.y<=12.f)return;
            break;
    }
    throw std::runtime_error("Invalid Storm geode control");
}
