#!/bin/bash

./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/SimpleSlideshow-debug.apk