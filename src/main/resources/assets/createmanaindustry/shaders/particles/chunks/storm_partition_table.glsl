uniform int uStormPartitions;
#define CMI_PARTITION_FN
#define CMI_PARTITION_PARAMETERS
#define CMI_PARTITION_LOW(i) correction.c[786432 + (i) * 2].xyz
#define CMI_PARTITION_HIGH(i) correction.c[786433 + (i) * 2].xyz
#pragma cmi_include chunks/storm_partition.glsl
#undef CMI_PARTITION_HIGH
#undef CMI_PARTITION_LOW
#undef CMI_PARTITION_PARAMETERS
#undef CMI_PARTITION_FN
