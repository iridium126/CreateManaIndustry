#pragma once
#include "StormStep.h"
#include <stdexcept>

inline bool geodeCommand(StormControl op) {
    return op.op>=CMI_RESOURCE_STORM_CONTROL_GEODE_STATE&&op.op<=CMI_RESOURCE_STORM_CONTROL_GEODE_SEAT;
}

inline bool geodeBodyCommand(StormControl op) {
    return op.op>=CMI_RESOURCE_STORM_CONTROL_GEODE_STATE&&op.op<=CMI_RESOURCE_STORM_CONTROL_GEODE_MOTION;
}

inline void validateGeodeCommand(StormControl op) {
    switch(op.op) {
        case CMI_RESOURCE_STORM_CONTROL_GEODE_STATE:
            if(!op.member&&op.flags<=CMI_RESOURCE_STORM_GEODE_PAUSED&&op.a.w>=0.f&&op.a.w<=96.f)return;
            break;
        case CMI_RESOURCE_STORM_CONTROL_GEODE_POSE:
        case CMI_RESOURCE_STORM_CONTROL_GEODE_MOTION:
            if(!op.member&&!op.flags)return;
            break;
        case CMI_RESOURCE_STORM_CONTROL_GEODE_SEAT:
            if(op.flags<=CMI_RESOURCE_STORM_GEODE_RELEASE)return;
            break;
    }
    throw std::runtime_error("Invalid Storm geode control");
}
