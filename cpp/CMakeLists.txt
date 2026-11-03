cmake_minimum_required(VERSION 3.16)
project(mihomod LANGUAGES CXX)

find_package(yaml-cpp 0.8 QUIET)
if(NOT yaml-cpp_FOUND)
  include(FetchContent)
  set(YAML_CPP_BUILD_TESTS OFF CACHE BOOL "" FORCE)
  set(YAML_CPP_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
  set(YAML_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
  set(CMAKE_POLICY_VERSION_MINIMUM 3.5)
  FetchContent_Declare(yaml-cpp
    GIT_REPOSITORY https://github.com/jbeder/yaml-cpp.git
    GIT_TAG 0.8.0
    GIT_SHALLOW TRUE
  )
  FetchContent_MakeAvailable(yaml-cpp)
endif()

add_executable(mihomod src/main.cpp)
target_include_directories(mihomod PRIVATE third_party/nlohmann-json/include)
target_link_libraries(mihomod PRIVATE yaml-cpp::yaml-cpp)
target_compile_features(mihomod PRIVATE cxx_std_17)
target_compile_options(mihomod PRIVATE -Wall -Wextra -Wpedantic)

if(ANDROID)
  target_compile_definitions(mihomod PRIVATE MIHOMOD_ANDROID=1)
endif()

# Runs inside the app for VPN mode without root; packaged into the APK as libvpnexec.so.
add_executable(mihomo-vpn-exec src/vpn_exec.cpp)
target_compile_features(mihomo-vpn-exec PRIVATE cxx_std_17)
target_compile_options(mihomo-vpn-exec PRIVATE -Wall -Wextra -Wpedantic)
