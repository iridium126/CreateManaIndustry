#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace cmi::xessfg::pacing {
struct MousePoint {
    int64_t x = 0, y = 0, event = 0, sampled = 0;
};

// Negative codes occupy the unused mouse-report field on copy-only outputs.
enum WarpSkip : int64_t {
    NoView = -2, Inactive = -3, NoBaseline = -4, Projection = -5, NoPair = -6,
    Focus = -7, NoReading = -8, Stale = -9, History = -10, Invalid = -11,
    Stationary = -12, Disabled = -13
};

struct CameraFrame {
    MousePoint mouse;
    float yaw = 0, pitch = 0, scaleX = 0, scaleY = 0, fx = 0, fy = 0;
    bool enabled = false;
    WarpSkip skip = NoView;
};

struct WarpTransform {
    float yawSin, yawCos, sourceSin, sourceCos, targetSin, targetCos, fx, fy;
    float historySin, historyCos, historyPitchSin, historyPitchCos;
    float historyFx, historyFy, historyValid, real;
    float cropX, cropY, requestYaw, requestPitch;
    float left, top, right, bottom;
    float appliedYaw, appliedPitch, inverseW, inverseH;
    float worldSin, worldCos, worldPitchSin, worldPitchCos;
    float worldFx, worldFy, compensation, poseTrusted;
};

// Capture only. Estimate geometric coverage on a regular grid, before HUD occlusion.
inline void coverage(const WarpTransform& t, int64_t* metrics) {
    unsigned outside = 0, filled = 0;
    constexpr unsigned nx = 64, ny = 40;
    for (unsigned j=0;j<ny;++j) {
        float v = ((2*j+1.f)/ny-1)*t.cropY/t.fy;
        float down = v*t.targetCos+t.targetSin, f = t.targetCos-v*t.targetSin;
        for (unsigned i=0;i<nx;++i) {
            float u = ((2*i+1.f)/nx-1)*t.cropX/t.fx;
            auto visible = [&](float sy,float cy,float sp,float cp,float fx,float fy) {
                float z = cy*f-sy*u, depth = sp*down+cp*z;
                return std::abs(fx*(cy*u+sy*f)) < depth && std::abs(fy*(cp*down-sp*z)) < depth;
            };
            if (visible(t.yawSin,t.yawCos,t.sourceSin,t.sourceCos,t.fx,t.fy)) continue;
            ++outside;
            if (t.historyValid && visible(t.historySin,t.historyCos,t.historyPitchSin,t.historyPitchCos,
                                         t.historyFx,t.historyFy)) ++filled;
        }
    }
    metrics[0] = outside*1000000ull/(nx*ny);
    metrics[1] = filled*1000000ull/(nx*ny);
    metrics[2] = metrics[0]-metrics[1];
}

inline bool rotation(const CameraFrame& a, const CameraFrame& b, unsigned ordinal, unsigned count,
                     MousePoint late, int64_t frequency, WarpTransform& transform, WarpSkip* why = nullptr,
                     unsigned width = 1, unsigned height = 1, unsigned padX = 0, unsigned padY = 0) {
    auto skip = [&](WarpSkip reason) { if (why) *why = reason; return false; };
    if (!late.sampled) return skip(NoReading);
    if (!b.enabled || !b.mouse.sampled || !count || ordinal >= count ||
        late.sampled < b.mouse.sampled || late.sampled - b.mouse.sampled > frequency * 120 / 1000) return skip(Stale);
    if (!(b.fx > 0 && b.fy > 0 && b.fx < 100 && b.fy < 100)) return skip(Projection);
    const float t = float(ordinal + 1) / count;
    float yaw = 0, pitch = b.pitch;
    const bool adjacent = a.enabled && a.mouse.sampled && a.mouse.sampled < b.mouse.sampled &&
        b.mouse.sampled - a.mouse.sampled <= frequency * 120 / 1000 &&
        a.fx > 0 && a.fy > 0 && std::isfinite(a.yaw) && std::isfinite(a.pitch);
    const float step = adjacent ? std::remainder(b.yaw-a.yaw,360.f) : 0;
    const float rise = adjacent ? b.pitch-a.pitch : 0;
    const bool smallTurn = std::abs(step)<30 && std::abs(rise)<30;
    const bool history = adjacent && smallTurn && std::abs(a.fx-b.fx)<=.03f && std::abs(a.fy-b.fy)<=.03f;
    // A fast pan can still have a trustworthy pose even when color history is unsafe.
    const float mx = float(double(b.mouse.x)-double(a.mouse.x))*b.scaleX;
    const float my = float(double(b.mouse.y)-double(a.mouse.y))*b.scaleY;
    auto agrees = [](float angle, float mouse) {
        return std::abs(angle-mouse) <= 4.f + .35f*std::abs(angle);
    };
    const bool tracked = adjacent && std::abs(step)<150 && std::abs(rise)<90 &&
        agrees(step,mx) && agrees(rise,std::clamp(a.pitch+my,-90.f,90.f)-a.pitch);
    float fx = b.fx, fy = b.fy;
    if (ordinal + 1 < count) {
        if (!adjacent || (!smallTurn && !tracked) || std::abs(a.fx/b.fx-1)>.1f ||
            std::abs(a.fy/b.fy-1)>.1f) return skip(History);
        yaw = step*(1-t);
        pitch = a.pitch + rise*t;
        fx = a.fx + (b.fx-a.fx)*t;
        fy = a.fy + (b.fy-a.fy)*t;
    }
    const float sourceToB = yaw;
    const float dx = float(double(late.x)-double(b.mouse.x))*b.scaleX;
    yaw += dx;
    const auto target = std::clamp(b.pitch + float(double(late.y) - double(b.mouse.y)) * b.scaleY, -90.f, 90.f);
    const bool continuous = tracked && late.event > b.mouse.sampled && late.event <= late.sampled &&
        std::abs(step)>=5 && step*dx>0 && std::abs(dx)<=240;
    if (!std::isfinite(yaw) || !std::isfinite(pitch) || !std::isfinite(target) ||
        (std::abs(yaw)>120 && !continuous) || std::abs(target-pitch)>90) return skip(Invalid);
    // Limit exposed borders at high zoom. Never amplify tiny sensor noise.
    constexpr float rad = .01745329252f;
    const auto limit = .35f / std::max({1.f, fx, fy});
    const float cx = 1 - 2.f * padX / width, cy = 1 - 2.f * padY / height;
    const float p = pitch * rad, dy = yaw * rad, dp = (target - pitch) * rad;
    const float magnitude = std::max(std::abs(dy), std::abs(dp));
    if (!magnitude) return skip(Stationary);
    float hi = std::min(1.f, limit / magnitude), lo = 0;
    // The extrema of a perspective homography with positive z lie at the corners.
    // Bound the residual outside the guard and preserve the requested turn direction.
    auto fit = [&](float scale) {
        float sy = std::sin(dy*scale), co = std::cos(dy*scale);
        float st = std::sin(p+dp*scale), ct = std::cos(p+dp*scale);
        float sp = std::sin(p), cp = std::cos(p);
        transform.left = transform.top = transform.right = transform.bottom = 0;
        for (float v : {-cy/fy,cy/fy}) for (float u : {-cx/fx,cx/fx}) {
            float down = v*ct+st, f = ct-v*st, forward = co*f-sy*u;
            float z = sp*down+cp*forward;
            if (z <= .01f) return false;
            float x = .5f+.5f*fx*(co*u+sy*f)/z, y = .5f+.5f*fy*(cp*down-sp*forward)/z;
            transform.left = std::max(transform.left,-x);
            transform.right = std::max(transform.right,x-1);
            transform.top = std::max(transform.top,-y);
            transform.bottom = std::max(transform.bottom,y-1);
        }
        return std::max({transform.left,transform.right,transform.top,transform.bottom}) <= .085f;
    };
    float scale = hi;
    // Ease into the corner bound over the last 10% of the legal range.
    // Probe slightly beyond the request so the shoulder starts before clipping.
    hi = std::min(hi/.9f, limit/magnitude);
    if (!fit(hi)) {
        for (int i=0;i<10;++i) {
            float mid = (lo+hi)*.5f;
            if (fit(mid)) lo = mid;
            else hi = mid;
        }
        hi = lo;
    }
    if (hi <= 0) return skip(Invalid);
    if (hi < 1.f/.9f) {
        const float u = std::clamp((1.f/hi-.9f)*5.f,0.f,1.f);
        scale = hi*(.9f+.2f*u-.1f*u*u);
    } else scale = 1;
    if (!fit(scale)) return skip(Invalid);
    const float y = dy*scale, d = dp*scale;
    if (std::abs(y) + std::abs(d) < .000001f) return skip(Stationary);
    const float l=transform.left, r=transform.right, up=transform.top, bottom=transform.bottom;
    transform = {std::sin(y), std::cos(y), std::sin(p), std::cos(p),
                 std::sin(p+d), std::cos(p+d), fx, fy};
    transform.cropX = cx;
    transform.cropY = cy;
    transform.left = l; transform.top = up;
    transform.right = r; transform.bottom = bottom;
    transform.requestYaw = yaw; transform.requestPitch = target-pitch;
    transform.appliedYaw = yaw*scale; transform.appliedPitch = (target-pitch)*scale;
    transform.inverseW = 1.f/width; transform.inverseH = 1.f/height;
    transform.real = ordinal + 1 == count;
    const float world = y-sourceToB*rad;
    transform.worldSin = std::sin(world);
    transform.worldCos = std::cos(world);
    transform.worldPitchSin = std::sin(b.pitch*rad);
    transform.worldPitchCos = std::cos(b.pitch*rad);
    transform.worldFx = b.fx;
    transform.worldFy = b.fy;
    transform.compensation = scale;
    transform.poseTrusted = !history && !transform.real;
    if (history) {
        const float h = y + std::remainder(b.yaw - a.yaw,360.f) * rad * t;
        transform.historySin = std::sin(h);
        transform.historyCos = std::cos(h);
        transform.historyPitchSin = std::sin(a.pitch * rad);
        transform.historyPitchCos = std::cos(a.pitch * rad);
        transform.historyFx = a.fx;
        transform.historyFy = a.fy;
        transform.historyValid = 1;
    }
    return true;
}
}
