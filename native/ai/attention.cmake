# The packaged v2613 source is immutable. Add optional call sites to
# its actor loops in a build-tree copy, leaving other revisions alone.
set(runtime "${core}/runtime.cpp")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${runtime}")
file(SHA256 "${runtime}" actual)
if(NOT actual STREQUAL "5b11a9275dbe75abfe17649d9391fc2737b26eb8e9391bacf81fd2da2521b8f0")
    message(STATUS "Miai: unrecognised runtime, using upstream attention")
    return()
endif()
file(READ "${runtime}" source)
set(anchor [=[                for (int32_t qk = 0; qk < K; ++qk) {
                    const float* qv = frame_qkv]=])
string(FIND "${source}" "${anchor}" pos)
set(tail [=[            }
        }

        linear_f32(total_rows, D, s_dim, ws.attn_out.data(), out_w]=])
string(FIND "${source}" "${tail}" endpos)
if(pos LESS 0 OR endpos LESS pos)
    message(STATUS "Miai: spatial loop not found, using upstream attention")
    return()
endif()
set(call [=[                const bool optimize = K == 39 && s_hd == 64 && mobile::attention_enabled();
                if (optimize && !mobile::check_attention()) {
                    mobile::spatial_head(frame_qkv + h * s_hd, s_qkv_dim, s_dim,
                        frame_out + h * s_hd, s_dim, s_scale, softmax_inplace);
                    continue;
                }
]=])
set(verify [=[                if (optimize) {
                    mobile::compare_head(frame_qkv + h * s_hd, s_qkv_dim, s_dim,
                        frame_out + h * s_hd, s_scale, softmax_inplace);
                }
]=])
string(REPLACE "${anchor}" "${call}${anchor}" source "${source}")
string(REPLACE "${tail}" "${verify}${tail}" source "${source}")
set(before [=[                    for (int32_t h = m * group; h < (m + 1) * group; ++h) {
                        const float* q = queries]=])
set(after [=[                    }
                }
            }
        }
    }
}

void MikiriRunner::run_batch_impl(]=])
string(FIND "${source}" "${before}" pos)
string(FIND "${source}" "${after}" endpos)
if(pos LESS 0 OR endpos LESS pos)
    message(STATUS "Miai: temporal loop not found, using upstream attention")
    return()
endif()
set(call [=[                    const bool optimize = dim == 64 && group == 3 && length >= 8 &&
                        length <= 128 && mobile::temporal_enabled();
                    const auto head = static_cast<size_t>(m * group) * dim;
                    const float* group_q = queries + row * query_stride + head;
                    float* group_out = output + row * as.temporal_q_dim() + head;
                    if (optimize && !mobile::check_temporal(length)) {
                        mobile::temporal_group(group_q, ws.temp_k.data()+begin, ws.temp_v.data()+begin,
                            length, scale, group_out, softmax_inplace);
                        continue;
                    }
]=])
set(verify [=[                    }
                    if (optimize) {
                        mobile::compare_temporal(group_q, ws.temp_k.data()+begin, ws.temp_v.data()+begin,
                            length, scale, group_out, softmax_inplace);
]=])
string(REPLACE "${before}" "${call}${before}" source "${source}")
string(REPLACE "${after}" "${verify}${after}" source "${source}")
set(copy "${CMAKE_CURRENT_BINARY_DIR}/actor_runtime.cpp")
file(WRITE "${copy}" "#include \"${CMAKE_CURRENT_SOURCE_DIR}/mobile_attention.hpp\"\n${source}")
set_source_files_properties("${runtime}" TARGET_DIRECTORY mikiri_core PROPERTIES HEADER_FILE_ONLY TRUE)
target_sources(mikiri_core PRIVATE "${copy}")
