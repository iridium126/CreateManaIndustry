#pragma once

// Stable member-index scheduler. Each queue has an independent cursor and pending count.
#define CMI_NAV_WORDS 4096u
#define CMI_NAV_MEMBER_MASK 131071u
#define CMI_NAV_KINDS 5u
#define CMI_NAV_REQUESTS (2u * CMI_NAV_KINDS)
#define CMI_NAV_GRANTS (CMI_NAV_REQUESTS + CMI_NAV_KINDS * CMI_NAV_WORDS)
#define CMI_NAV_PREVIOUS (CMI_NAV_GRANTS + CMI_NAV_KINDS * CMI_NAV_WORDS)
#define CMI_NAV_HINTS (CMI_NAV_PREVIOUS + 1u + 288u)
#define CMI_NAV_STORAGE_WORDS (CMI_NAV_HINTS + 4096u)
#define CMI_NAV_RETURN 0u
#define CMI_NAV_GATHER 1u
#define CMI_NAV_GEODE 2u
#define CMI_NAV_OUTER 3u
#define CMI_NAV_ESCAPE 4u

#ifdef CMI_NAV_FUNCTION
CMI_NAV_FUNCTION void selectStormSearches(CMI_NAV_PARAMETER uint kind,uint quota) {
    uint start=CMI_NAV_READ(kind), selected=0u;
    uint firstWord=start>>5u, firstMask=0xffffffffu<<(start&31u);
    uint requestBase=CMI_NAV_REQUESTS+kind*CMI_NAV_WORDS;
    uint grantBase=CMI_NAV_GRANTS+kind*CMI_NAV_WORDS;
    uint pending=CMI_NAV_READ(CMI_NAV_KINDS+kind);
    for(uint scan=0u;scan<=CMI_NAV_WORDS&&selected<quota&&selected<pending;scan++){
        uint word=(firstWord+scan)&(CMI_NAV_WORDS-1u);
        uint mask=CMI_NAV_READ(requestBase+word);
        if(scan==0u)mask&=firstMask;
        if(scan==CMI_NAV_WORDS)mask&=~firstMask;
        while(mask!=0u&&selected<quota){
            uint bit=CMI_NAV_LSB(mask), member=word*32u+bit, flag=1u<<bit;
            mask&=mask-1u;
            CMI_NAV_WRITE(requestBase+word,CMI_NAV_READ(requestBase+word)&~flag);
            CMI_NAV_WRITE(grantBase+word,CMI_NAV_READ(grantBase+word)|flag);
            uint output=CMI_NAV_READ(CMI_NAV_PREVIOUS);
#ifdef CMI_NAV_MEMBER_GRANTS
            CMI_NAV_WRITE(CMI_NAV_PREVIOUS+1u+output,kind*(CMI_NAV_MEMBER_MASK+1u)+member);
#else
            CMI_NAV_WRITE(CMI_NAV_PREVIOUS+1u+output,kind*CMI_NAV_WORDS+word);
#endif
            CMI_NAV_WRITE(CMI_NAV_PREVIOUS,output+1u);
            CMI_NAV_WRITE(kind,(member+1u)&CMI_NAV_MEMBER_MASK);
            selected++;
        }
    }
    CMI_NAV_WRITE(CMI_NAV_KINDS+kind,pending-selected);
}

CMI_NAV_FUNCTION void scheduleStormSearches(CMI_NAV_PARAMETER uint rotation) {
    uint previous=CMI_NAV_READ(CMI_NAV_PREVIOUS);
    for(uint i=0u;i<previous;i++){
        uint word=CMI_NAV_READ(CMI_NAV_PREVIOUS+1u+i);
#ifdef CMI_NAV_MEMBER_GRANTS
        word>>=5u;
#endif
        CMI_NAV_WRITE(CMI_NAV_GRANTS+word,0u);
    }
    CMI_NAV_WRITE(CMI_NAV_PREVIOUS,0u);
    selectStormSearches(CMI_NAV_ARGUMENT CMI_NAV_RETURN,112u);
    selectStormSearches(CMI_NAV_ARGUMENT CMI_NAV_OUTER,16u);
    selectStormSearches(CMI_NAV_ARGUMENT CMI_NAV_GATHER,96u);
    selectStormSearches(CMI_NAV_ARGUMENT CMI_NAV_GEODE,32u);
    uint kind=rotation&1u;
    selectStormSearches(CMI_NAV_ARGUMENT kind,256u-CMI_NAV_READ(CMI_NAV_PREVIOUS));
    selectStormSearches(CMI_NAV_ARGUMENT 1u-kind,256u-CMI_NAV_READ(CMI_NAV_PREVIOUS));
    selectStormSearches(CMI_NAV_ARGUMENT CMI_NAV_ESCAPE,32u);
}
#endif
