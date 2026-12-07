cmake_minimum_required(VERSION 3.22.1)
project(phoneserver C)
add_library(phoneserver SHARED terminal.c)
target_link_options(phoneserver PRIVATE "-Wl,-z,max-page-size=16384")
