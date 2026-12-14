#!/usr/bin/env bash
# Syntax-check the page engine and run its behavioural tests in Node.
set -e
cd "$(dirname "$0")"
node --check assets/automation.js
node test/automation.test.js
