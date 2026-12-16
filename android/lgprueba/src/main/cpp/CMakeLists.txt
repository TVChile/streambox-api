cmake_minimum_required(VERSION 3.22.1)
project(nodestart CXX)
# Node (nodejs-mobile) ya compilado: lo deja scripts/lgprueba-node.sh en jniLibs/<procesador>/libnode.so
add_library(libnode SHARED IMPORTED)
set_target_properties(libnode PROPERTIES IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libnode.so)
add_library(nodestart SHARED nodestart.cpp)
target_link_libraries(nodestart libnode log)
