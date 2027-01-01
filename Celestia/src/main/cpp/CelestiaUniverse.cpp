// CelestiaUniverse.cpp
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

#include "CelestiaSelection.h"
#include <celengine/body.h>
#include <celengine/location.h>
#include <celengine/observer.h>
#include <celengine/starbrowser.h>
#include <celengine/universe.h>
#include <celutil/gettext.h>

#include <map>
#include <vector>
#include <string>

#include <json.hpp>

extern "C"
JNIEXPORT jlong JNICALL
Java_space_celestia_celestia_Universe_c_1getStarCatalog(JNIEnv *env, jclass clazz, jlong pointer) {
    auto u = fromHandle<Universe>(pointer);
    return toHandle(u->getStarCatalog());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_space_celestia_celestia_Universe_c_1getPathForSelection(JNIEnv *env, jclass clazz,
                                                         jlong pointer, jobject selection) {
    auto u = fromHandle<Universe>(pointer);
    const Selection sel = javaSelectionAsSelection(env, selection);
    std::string path;
    switch (sel.getType()) {
        case SelectionType::Star:
            path = u->getStarCatalog()->getStarName(*sel.star(), false);
            break;
        case SelectionType::Body:
            path = sel.body()->getPath(u->getStarCatalog());
            break;
        case SelectionType::DeepSky:
            path = u->getDSOCatalog()->getDSOName(sel.deepsky(), false);
            break;
        case SelectionType::Location:
            path = sel.location()->getPath(u->getStarCatalog());
            break;
        default:
            break;
    }
    return env->NewStringUTF(path.c_str());
}

extern "C"
JNIEXPORT jlong JNICALL
Java_space_celestia_celestia_Universe_c_1getDSOCatalog(JNIEnv *env, jclass clazz, jlong pointer) {
    auto u = fromHandle<Universe>(pointer);
    return toHandle(u->getDSOCatalog());
}

extern "C"
JNIEXPORT jlong JNICALL
Java_space_celestia_celestia_Universe_c_1getStarBrowser(JNIEnv *env, jclass clazz, jlong pointer,
                                                        jint kind, jlong observer) {
    const jint KIND_NEAREST       = 0;
    const jint KIND_BRIGHTER      = 1;
    const jint KIND_BRIGHTEST     = 2;
    const jint KIND_WITH_PLANETS  = 3;
    auto u = fromHandle<Universe>(pointer);
    auto o = fromHandle<Observer>(observer);
    auto b = new celestia::engine::StarBrowser(u);
    switch (kind)
    {
    case KIND_NEAREST:
        b->setComparison(celestia::engine::StarBrowser::Comparison::Nearest);
        b->setFilter(celestia::engine::StarBrowser::Filter::Visible);
        break;
    case KIND_BRIGHTER:
        b->setComparison(celestia::engine::StarBrowser::Comparison::ApparentMagnitude);
        b->setFilter(celestia::engine::StarBrowser::Filter::Visible);
        break;
    case KIND_BRIGHTEST:
        b->setComparison(celestia::engine::StarBrowser::Comparison::AbsoluteMagnitude);
        b->setFilter(celestia::engine::StarBrowser::Filter::Visible);
        break;
    case KIND_WITH_PLANETS:
        b->setComparison(celestia::engine::StarBrowser::Comparison::Nearest);
        b->setFilter(celestia::engine::StarBrowser::Filter::WithPlanets);
        break;
    default:
        break;
    }
    b->setPosition(o->getPosition());
    b->setTime(o->getTime());
    return toHandle(b);
}

using json = nlohmann::json;

const static std::string BROWSER_ITEM_NAME_KEY = "name";
const static std::string BROWSER_ITEM_TYPE_KEY = "type";
const static jint BROWSER_ITEM_TYPE_BODY = 0;
const static jint BROWSER_ITEM_TYPE_LOCATION = 1;
const static std::string BROWSER_ITEM_POINTER_KEY = "pointer";
const static std::string BROWSER_ITEM_CHILDREN_KEY = "children";

using BrowserItemMap = std::map<std::string, std::pair<jlong, std::string>>;

static std::string uniqueBrowserKey(const auto& items, const std::string& name)
{
    auto key = name;
    for (int index = 2; items.contains(key); ++index)
        key = name + " (" + std::to_string(index) + ")";
    return key;
}

static json create_browser_item(std::string const& name, jint key, const BrowserItemMap &mp) {
    json j;
    j[BROWSER_ITEM_NAME_KEY] = name;
    json items;
    for (const auto &[itemKey, value] : mp) {
        const auto &[itemPointer, itemName] = value;
        json item;
        item[BROWSER_ITEM_POINTER_KEY] = itemPointer;
        item[BROWSER_ITEM_NAME_KEY] = itemName;
        item[BROWSER_ITEM_TYPE_KEY] = key;
        items[itemKey] = item;
    }
    j[BROWSER_ITEM_CHILDREN_KEY] = items;
    return j;
}

static void addSurfaceFeatures(json& parent, const BrowserItemMap& features)
{
    if (features.empty())
        return;
    std::string name = _("Surface Features");
    parent[uniqueBrowserKey(parent, name)] = create_browser_item(name, BROWSER_ITEM_TYPE_BODY, features);
}

static void create_browser_item_and_add(json &parent, std::string const& name, int key, const BrowserItemMap &mp) {
    parent[uniqueBrowserKey(parent, name)] = create_browser_item(name, key, mp);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_space_celestia_celestia_Universe_c_1getChildrenForStar(JNIEnv *env, jclass clazz, jlong ptr, jlong pointer) {
    auto u = fromHandle<Universe>(ptr);
    SolarSystem *ss = u->getSolarSystem(fromHandle<Star>(pointer));

    PlanetarySystem *sys = nullptr;
    if (ss) sys = ss->getPlanets();

    json j;

    if (sys) {
        std::vector<Body*> children;
        sys->appendSelectableChildren(children);
        BrowserItemMap topLevel;
        BrowserItemMap planets;
        BrowserItemMap dwarfPlanets;
        BrowserItemMap minorMoons;
        BrowserItemMap asteroids;
        BrowserItemMap comets;
        BrowserItemMap spacecrafts;
        BrowserItemMap surfaceFeatures;

        for (Body* body : children) {
            if (body->getName().empty())
                continue;

            std::string name = body->getName(true);
            auto jitem = make_pair(toHandle(body), name);

            auto bodyClass  = body->getClassification();

            switch (bodyClass)
            {
                case BodyClassification::Invisible:
                case BodyClassification::Diffuse:
                case BodyClassification::Component:
                    continue;
                case BodyClassification::Planet:
                    planets[uniqueBrowserKey(planets, name)] = jitem;
                    break;
                case BodyClassification::DwarfPlanet:
                    dwarfPlanets[uniqueBrowserKey(dwarfPlanets, name)] = jitem;
                    break;
                case BodyClassification::Moon:
                case BodyClassification::MinorMoon:
                    if (body->getRadius() < 100.0f || BodyClassification::MinorMoon == bodyClass)
                        minorMoons[uniqueBrowserKey(minorMoons, name)] = jitem;
                    else
                        topLevel[uniqueBrowserKey(topLevel, name)] = jitem;
                    break;
                case BodyClassification::Asteroid:
                    asteroids[uniqueBrowserKey(asteroids, name)] = jitem;
                    break;
                case BodyClassification::Comet:
                    comets[uniqueBrowserKey(comets, name)] = jitem;
                    break;
                case BodyClassification::Spacecraft:
                    spacecrafts[uniqueBrowserKey(spacecrafts, name)] = jitem;
                    break;
                case BodyClassification::SurfaceFeature:
                    surfaceFeatures[uniqueBrowserKey(surfaceFeatures, name)] = jitem;
                    break;
                default:
                    topLevel[uniqueBrowserKey(topLevel, name)] = jitem;
                    break;
            }
        }

        for (const auto &[itemKey, value] : topLevel) {
            const auto &[itemPointer, itemName] = value;
            json item;
            item[BROWSER_ITEM_POINTER_KEY] = itemPointer;
            item[BROWSER_ITEM_NAME_KEY] = itemName;
            item[BROWSER_ITEM_TYPE_KEY] = BROWSER_ITEM_TYPE_BODY;
            j[itemKey] = item;
        }

        if (!planets.empty())
            create_browser_item_and_add(j, _("Planets"), BROWSER_ITEM_TYPE_BODY, planets);

        if (!dwarfPlanets.empty())
            create_browser_item_and_add(j, _("Dwarf Planets"), BROWSER_ITEM_TYPE_BODY, dwarfPlanets);

        if (!minorMoons.empty())
            create_browser_item_and_add(j, _("Minor Moons"), BROWSER_ITEM_TYPE_BODY, minorMoons);

        if (!asteroids.empty())
            create_browser_item_and_add(j, _("Asteroids"), BROWSER_ITEM_TYPE_BODY, asteroids);

        if (!comets.empty())
            create_browser_item_and_add(j, _("Comets"), BROWSER_ITEM_TYPE_BODY, comets);

        if (!spacecrafts.empty())
            create_browser_item_and_add(j, _("Spacecraft"), BROWSER_ITEM_TYPE_BODY, spacecrafts);

        addSurfaceFeatures(j, surfaceFeatures);
    }

    return env->NewStringUTF(j.dump(-1, ' ', false, nlohmann::detail::error_handler_t::replace).c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_space_celestia_celestia_Universe_c_1getChildrenForBody(JNIEnv *env, jclass clazz, jlong ptr, jlong pointer) {
    auto b = fromHandle<Body>(pointer);
    PlanetarySystem* sys = b->getSatellites();

    json j;

    if (sys)
    {
        std::vector<Body*> children;
        sys->appendSelectableChildren(children);

        BrowserItemMap topLevel;
        BrowserItemMap minorMoons;
        BrowserItemMap comets;
        BrowserItemMap spacecrafts;
        BrowserItemMap surfaceFeatures;

        for (Body* body : children)
        {
            if (body->getName().empty())
                continue;

            std::string name = body->getName(true);
            auto jitem = make_pair(toHandle(body), name);

            auto bodyClass  = body->getClassification();

            if (bodyClass == BodyClassification::Asteroid) bodyClass = BodyClassification::Moon;

            switch (bodyClass)
            {
                case BodyClassification::Invisible:
                case BodyClassification::Diffuse:
                case BodyClassification::Component:
                    continue;
                case BodyClassification::Moon:
                case BodyClassification::MinorMoon:
                    if (body->getRadius() < 100.0f || BodyClassification::MinorMoon == bodyClass)
                        minorMoons[uniqueBrowserKey(minorMoons, name)] = jitem;
                    else
                        topLevel[uniqueBrowserKey(topLevel, name)] = jitem;
                    break;
                case BodyClassification::Comet:
                    comets[uniqueBrowserKey(comets, name)] = jitem;
                    break;
                case BodyClassification::Spacecraft:
                    spacecrafts[uniqueBrowserKey(spacecrafts, name)] = jitem;
                    break;
                case BodyClassification::SurfaceFeature:
                    surfaceFeatures[uniqueBrowserKey(surfaceFeatures, name)] = jitem;
                    break;
                default:
                    topLevel[uniqueBrowserKey(topLevel, name)] = jitem;
                    break;
            }
        }

        for (const auto &[itemKey, value] : topLevel) {
            const auto &[itemPointer, itemName] = value;
            json item;
            item[BROWSER_ITEM_POINTER_KEY] = itemPointer;
            item[BROWSER_ITEM_NAME_KEY] = itemName;
            item[BROWSER_ITEM_TYPE_KEY] = BROWSER_ITEM_TYPE_BODY;
            j[itemKey] = item;
        }

        if (!minorMoons.empty())
            create_browser_item_and_add(j, _("Minor Moons"), BROWSER_ITEM_TYPE_BODY, minorMoons);

        if (!comets.empty())
            create_browser_item_and_add(j, _("Comets"), BROWSER_ITEM_TYPE_BODY, comets);

        if (!spacecrafts.empty())
            create_browser_item_and_add(j, _("Spacecraft"), BROWSER_ITEM_TYPE_BODY, spacecrafts);

        addSurfaceFeatures(j, surfaceFeatures);
    }

    auto locations = GetBodyFeaturesManager()->getLocations(b);
    if (locations.has_value() && !locations->empty())
    {
        BrowserItemMap locationsMap;
        for (const auto loc : *locations)
        {
            if (!loc->isSelectable())
                continue;
            auto name = loc->getName(true);
            if (name.empty())
                continue;

            locationsMap[name] = make_pair(toHandle(loc), name);
        }
        if (!locationsMap.empty())
            create_browser_item_and_add(j, _("Locations"), BROWSER_ITEM_TYPE_LOCATION, locationsMap);
    }

    return env->NewStringUTF(j.dump(-1, ' ', false, nlohmann::detail::error_handler_t::replace).c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Universe_c_1mark(JNIEnv *env, jclass clazz,
                                                         jlong ptr, jobject selection,
                                                         jint marker) {
    auto u = fromHandle<Universe>(ptr);
    u->markObject(javaSelectionAsSelection(env, selection), celestia::engine::MarkerRepresentation(celestia::engine::MarkerSymbol(marker), 10.0f, Color(0.0f, 1.0f, 0.0f, 0.9f)), 1);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Universe_c_1unmark(JNIEnv *env, jclass clazz,
                                                           jlong ptr, jobject selection) {
    auto u = fromHandle<Universe>(ptr);
    u->unmarkObject(javaSelectionAsSelection(env, selection), 1);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Universe_c_1unmarkAll(JNIEnv *env, jclass clazz,
                                                              jlong ptr) {
    auto u = fromHandle<Universe>(ptr);
    u->unmarkAll();
}

extern "C"
JNIEXPORT jstring JNICALL
Java_space_celestia_celestia_Universe_c_1getWebInfoURLForSelection(JNIEnv *env, jclass clazz,
                                                                   jlong pointer,
                                                                   jobject selection) {
    auto u = fromHandle<Universe>(pointer);
    auto url = u->getInfoURL(javaSelectionAsSelection(env, selection));
    return url.empty() ? nullptr : env->NewStringUTF(url.data());
}