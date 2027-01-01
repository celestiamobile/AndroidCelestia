#!/bin/sh

cd `dirname $0`

CELESTIA_ROOT=$1/CelestiaResources
CELESTIA_REPO_ROOT=`pwd`/../../Celestia

mkdir -p $CELESTIA_ROOT

CELESTIA_CONTENT_REPO_ROOT=`pwd`/../../CelestiaContent

for directory in 'effects' 'fonts' 'images' 'locale' 'scripts' 'shaders';do
    f=$CELESTIA_REPO_ROOT/$directory
    if [ ! -f $CELESTIA_ROOT/$directory ] || [ $f -nt $CELESTIA_ROOT/$directory ];then
        echo "rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='*.wgsl' $f $CELESTIA_ROOT"
        rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='*.wgsl' $f $CELESTIA_ROOT
    fi
done

for directory in 'data' 'extras' 'extras-standard' 'models' 'textures';do
    f=$CELESTIA_CONTENT_REPO_ROOT/$directory
    if [ ! -f $CELESTIA_ROOT/$directory ] || [ $f -nt $CELESTIA_ROOT/$directory ];then
        echo "rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='well-known-dsonames.txt' --exclude='well-known-starnames.txt' $f $CELESTIA_ROOT"
        rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='well-known-dsonames.txt' --exclude='well-known-starnames.txt' $f $CELESTIA_ROOT
    fi
done

f=$CELESTIA_CONTENT_REPO_ROOT/models-extra
if [ -d $f ];then
    echo "rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='well-known-dsonames.txt' --exclude='well-known-starnames.txt' $f/ $CELESTIA_ROOT/models"
    rsync -rv --quiet --exclude='CMakeLists.txt' --exclude='well-known-dsonames.txt' --exclude='well-known-starnames.txt' $f/ $CELESTIA_ROOT/models
fi

for file in "controls.txt" "demo.cel" "guide.cel" "start.cel" "COPYING" "AUTHORS" "TRANSLATORS";do
    f=$CELESTIA_REPO_ROOT/$file
    if [ ! -f $CELESTIA_ROOT/$file ] || [ $f -nt $CELESTIA_ROOT/$file ];then
        echo "cp $f $CELESTIA_ROOT/$file"
        cp $f $CELESTIA_ROOT/$file
    fi
done

cp $CELESTIA_REPO_ROOT/celestia.cfg.in $CELESTIA_ROOT/celestia.cfg
TO_REPLACE="@CELCFG_EXTRAS_DIRS@"
NEW_STRING=""

if [ "$(uname)" = "Darwin" ]; then
    sed -i '' -e "s#${TO_REPLACE}#${NEW_STRING}#g" $CELESTIA_ROOT/celestia.cfg
else
    sed -i "s#${TO_REPLACE}#${NEW_STRING}#g" $CELESTIA_ROOT/celestia.cfg
fi
