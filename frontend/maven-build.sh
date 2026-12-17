#!/bin/sh

# it seems like we dont need a full/absolute url here
#export PUBLIC_URL=https://example.com/react/
export PUBLIC_URL=/react/
export SITE_NAME="Wildbook"

npm install react-app-rewired

cd frontend

# Use `npm ci` for consistent and faster installs in production, as it installs exact versions 
# from `package-lock.json` without modifying it, ensuring stability across environments.
npm ci

npm run jest

# A failed React build must fail the Maven build; otherwise the WAR ships without a fresh bundle.
# CI=false so CI stops on the same errors a release build stops on: with CI=true (as GitHub
# Actions sets it), react-scripts also treats every lint warning as an error.
CI=false npm run build || exit 1

rsync -a build/ ../src/main/webapp/react || exit 1



# hacky cleanup of changes left over
cd ..
git checkout -- package.json package-lock.json

