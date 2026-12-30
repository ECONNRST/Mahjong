// Miai 2613 actor spatial attention. Use one lane per independent key.
// Accumulate each score from feature 0 through 63 in the original order.
// No approximate softmax, altered precision or persistent caches.
#pragma once

#include <arm_neon.h>
#include <cstdint>
#include <cstring>

namespace mikiri::mobile {
bool attention_enabled();
bool check_attention();
void accept_attention(bool exact);
bool temporal_enabled();
bool check_temporal(int length);
void accept_temporal(int length, bool exact);

inline float32x4x4_t transpose4(float32x4_t a, float32x4_t b, float32x4_t c, float32x4_t d) {
    const auto ab = vtrnq_f32(a, b), cd = vtrnq_f32(c, d);
    float32x4x4_t out;
    for (int i = 0; i < 2; ++i) {
        out.val[i] = vcombine_f32(vget_low_f32(ab.val[i]), vget_low_f32(cd.val[i]));
        out.val[i+2] = vcombine_f32(vget_high_f32(ab.val[i]), vget_high_f32(cd.val[i]));
    }
    return out;
}

inline void transpose(const float* src, int stride, float32x4_t (&key)[64][10]) {
    for (int j = 0; j < 10; ++j) {
        const float* base = src + j * 4 * stride;
        for (int d = 0; d < 64; d += 4) {
            const auto a = vld1q_f32(base + d);
            const auto b = vld1q_f32(base + stride + d);
            const auto c = vld1q_f32(base + 2 * stride + d);
            // 39 keys: the 40th lane is padding and never enters softmax.
            const auto e = j == 9 ? vdupq_n_f32(0) : vld1q_f32(base + 3 * stride + d);
            const auto cols = transpose4(a, b, c, e);
            for (int i = 0; i < 4; ++i) key[d + i][j] = cols.val[i];
        }
    }
}

template<class Softmax>
inline void spatial_head(const float* qkv, int stride, int dim, float* output, int outStride,
                         float scale, Softmax softmax) {
    // NDK r28c uses FMUL then ordered FADD for the 64-wide score
    // reduction. Weighted values below do use FMLA. Match both roundings.
#pragma clang fp contract(off)
    float32x4_t key[64][10];
    transpose(qkv + dim, stride, key);
    for (int q = 0; q < 39; ++q) {
        const float* query = qkv + q * stride;
        float32x4_t sums[10] = {};
        for (int d = 0; d < 64; ++d) {
#pragma clang loop unroll(full)
            for (int j = 0; j < 10; ++j)
                sums[j] = vaddq_f32(sums[j], vmulq_n_f32(key[d][j], query[d]));
        }
        float scores[40];
        for (int j = 0; j < 10; ++j)
            vst1q_f32(scores + 4 * j, vmulq_n_f32(sums[j], scale));
        softmax(scores, 39);
        float32x4_t result[16] = {};
        for (int j = 0; j < 39; ++j) {
            const float* v = qkv + 2 * dim + j * stride;
#pragma clang loop unroll(full)
            for (int i = 0; i < 16; ++i)
                result[i] = vfmaq_n_f32(result[i], vld1q_f32(v + i * 4), scores[j]);
        }
        for (int i = 0; i < 16; ++i)
            vst1q_f32(output + q * outStride + i * 4, result[i]);
    }
}

// Verify against the upstream head already in output. Leave that head in
// place during calibration, including if the candidate fails the check.
template<class Softmax>
inline void compare_head(const float* qkv, int stride, int dim, const float* output,
                         float scale, Softmax softmax) {
    float candidate[39 * 64];
    spatial_head(qkv, stride, dim, candidate, 64, scale, softmax);
    for (int q = 0; q < 39; ++q) {
        if (std::memcmp(candidate + q * 64, output + q * dim, 64 * sizeof(float))) {
            accept_attention(false);
            return;
        }
    }
    accept_attention(true);
}

// One temporal K/V stream serves three query heads. Keep one such head per
// lane and reuse each chronological key and value across the three heads.
template<int Count>
inline void temporal_dots(const float32x4_t* query, const float* k, int offset,
                          float scale, float (&scores)[3][128]) {
    float32x4_t sum[Count] = {};
    for (int d = 0; d < 64; d += 4) {
#pragma clang loop unroll(full)
        for (int j = 0; j < Count; ++j) {
            const auto v = vld1q_f32(k + (offset + j) * 64 + d);
            sum[j] = vfmaq_laneq_f32(sum[j], query[d], v, 0);
            sum[j] = vfmaq_laneq_f32(sum[j], query[d+1], v, 1);
            sum[j] = vfmaq_laneq_f32(sum[j], query[d+2], v, 2);
            sum[j] = vfmaq_laneq_f32(sum[j], query[d+3], v, 3);
        }
    }
    for (int j = 0; j < Count; j += 4) {
        const auto heads = transpose4(sum[j], sum[j+1], sum[j+2], sum[j+3]);
        for (int h = 0; h < 3; ++h)
            vst1q_f32(scores[h] + offset + j, vmulq_n_f32(heads.val[h], scale));
    }
}

template<class Softmax>
inline void temporal_group(const float* q, const float* k, const float* v, int length,
                            float scale, float* out, Softmax softmax) {
#pragma clang fp contract(off)
    float32x4_t query[64];
    for (int d = 0; d < 64; d += 4) {
        const auto cols = transpose4(vld1q_f32(q+d), vld1q_f32(q+64+d),
                                     vld1q_f32(q+128+d), vdupq_n_f32(0));
        for (int i = 0; i < 4; ++i) query[d+i] = cols.val[i];
    }
    float scores[3][128];
    int j = 0;
    for (; j+12 <= length; j += 12) temporal_dots<12>(query, k, j, scale, scores);
    for (; j+4 <= length; j += 4) temporal_dots<4>(query, k, j, scale, scores);
    // Upstream temporal_scores fuses blocks of four scores. Its final 1..3
    // keys are scalar reductions, with multiplication rounded before addition.
    for (; j < length; ++j) {
        auto dot = vdupq_n_f32(0);
        for (int d = 0; d < 64; ++d)
            dot = vaddq_f32(dot, vmulq_n_f32(query[d], k[j * 64 + d]));
        const auto scaled = vmulq_n_f32(dot, scale);
        for (int h = 0; h < 3; ++h) scores[h][j] = scaled[h];
    }
    for (auto& row : scores) softmax(row, length);
    for (int d = 0; d < 64; d += 16) {
        float32x4_t acc[3][4] = {};
        for (int t = 0; t < length; ++t) {
#pragma clang loop unroll(full)
            for (int i = 0; i < 4; ++i) {
                const auto values = vld1q_f32(v + t * 64 + d + i * 4);
#pragma clang loop unroll(full)
                for (int h = 0; h < 3; ++h)
                    acc[h][i] = vfmaq_n_f32(acc[h][i], values, scores[h][t]);
            }
        }
        for (int h = 0; h < 3; ++h)
            for (int i = 0; i < 4; ++i)
                vst1q_f32(out + h * 64 + d + i * 4, acc[h][i]);
    }
}

template<class Softmax>
inline void compare_temporal(const float* q, const float* k, const float* v, int length,
                              float scale, const float* out, Softmax softmax) {
    float check[3 * 64];
    temporal_group(q, k, v, length, scale, check, softmax);
    accept_temporal(length, std::memcmp(check, out, sizeof(check)) == 0);
}
}  // namespace mikiri::mobile
