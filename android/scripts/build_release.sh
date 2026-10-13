#!/bin/bash

./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/SimpleSlideshow-release.apk