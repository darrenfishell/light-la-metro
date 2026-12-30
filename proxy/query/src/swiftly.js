/**
 * Normalize Swiftly GTFS-RT trip-updates JSON into the Light Phone station
 * contract. Accepts protobuf-JSON camelCase and the snake_case `format=human`
 * field names from Swiftly's docs.
 */

import {
  LAST_STOP_DIR,
  LINE_BY_ROUTE,
  STOP_DIR,
  TOOL_ROUTES,
  TRIP_DIR,
} from "./gtfs-index.js";

const TOOL_ROUTE_SET = new Set(TOOL_ROUTES);

export function normalizeRouteId(id) {
  const trimmed = String(id || "").trim();
  const dash = trimmed.indexOf("-");
  return dash > 0 ? trimmed.slice(0, dash) : trimmed;
}

export function feedEntities(feed) {
  if (Array.isArray(feed?.entity)) return feed.entity;
  if (Array.isArray(feed?.entities)) return feed.entities;
  return [];
}

export function normalizeTripUpdateFeeds(feeds, fetchedAtSec) {
  const departures = [];
  for (const feed of feeds) {
    for (const entity of feedEntities(feed)) {
      departures.push(...departuresFromEntity(entity));
    }
  }
  departures.sort((a, b) => a.epoch_seconds - b.epoch_seconds);
  return {
    source: "swiftly",
    fetched_at: fetchedAtSec,
    departures,
  };
}

export function filterDepartures(snapshot, routeFilter, stopFilter) {
  const routes = new Set([...routeFilter].map(normalizeRouteId).filter(Boolean));
  const stops = new Set([...stopFilter].map((id) => String(id).trim()).filter(Boolean));
  const departures = snapshot.departures.filter((dep) => {
    if (routes.size > 0 && !routes.has(normalizeRouteId(dep.route_id))) return false;
    // Prefer requested stops, but keep other stops on the same routes so a
    // GTFS stop_id mismatch still lets the tool match by route + direction.
    if (stops.size > 0 && dep.stop_id && stops.has(dep.stop_id)) return true;
    return stops.size === 0 || routes.size > 0;
  });
  return {
    source: snapshot.source,
    fetched_at: snapshot.fetched_at,
    departures,
  };
}

function departuresFromEntity(entity) {
  const update = pick(entity, "tripUpdate", "trip_update");
  if (!update) return [];

  const trip = pick(update, "trip") || {};
  const routeId = String(pick(trip, "routeId", "route_id") || "");
  const route = normalizeRouteId(routeId);
  if (!TOOL_ROUTE_SET.has(route)) return [];

  const tripRel = scheduleRelationship(pick(trip, "scheduleRelationship", "schedule_relationship"));
  const tripCancelled = tripRel === "CANCELED" || tripRel === "CANCELLED";
  const stopUpdates = asArray(pick(update, "stopTimeUpdate", "stop_time_update"));
  const directionId = inferDirection(trip, route, stopUpdates);
  if (directionId !== 0 && directionId !== 1) return [];

  const line = LINE_BY_ROUTE[route] || "";
  const rows = [];
  for (const stop of stopUpdates) {
    const stopRel = scheduleRelationship(pick(stop, "scheduleRelationship", "schedule_relationship"));
    if (stopRel === "SKIPPED" || stopRel === "NO_DATA") continue;

    const epoch = stopEpoch(stop);
    if (epoch == null) continue;

    const stopIdRaw = pick(stop, "stopId", "stop_id");
    rows.push({
      route_id: routeId || route,
      line,
      direction_id: directionId,
      stop_id: stopIdRaw != null ? String(stopIdRaw) : null,
      epoch_seconds: epoch,
      live: true,
      cancelled: tripCancelled || stopRel === "CANCELED" || stopRel === "CANCELLED",
    });
  }
  return rows;
}

function inferDirection(trip, route, stopUpdates) {
  const fromFeed = asDirection(pick(trip, "directionId", "direction_id"));
  if (fromFeed != null) return fromFeed;

  const tripId = String(pick(trip, "tripId", "trip_id") || "");
  if (tripId && TRIP_DIR[tripId] != null) return TRIP_DIR[tripId];

  const lastStop = lastStopId(stopUpdates);
  if (lastStop) {
    const lastDir = LAST_STOP_DIR[`${route}|${lastStop}`];
    if (lastDir === 0 || lastDir === 1) return lastDir;
  }

  for (const stop of stopUpdates) {
    const stopId = pick(stop, "stopId", "stop_id");
    if (stopId == null) continue;
    const stopDir = STOP_DIR[`${route}|${stopId}`];
    if (stopDir === 0 || stopDir === 1) return stopDir;
  }
  return null;
}

function lastStopId(stopUpdates) {
  for (let i = stopUpdates.length - 1; i >= 0; i -= 1) {
    const stopId = pick(stopUpdates[i], "stopId", "stop_id");
    if (stopId != null && String(stopId).trim()) return String(stopId);
  }
  return null;
}

function stopEpoch(stop) {
  const departure = pick(stop, "departure") || {};
  const arrival = pick(stop, "arrival") || {};
  return asEpoch(pick(departure, "time")) ?? asEpoch(pick(arrival, "time"));
}

function pick(obj, ...keys) {
  if (!obj || typeof obj !== "object") return undefined;
  for (const key of keys) {
    if (obj[key] != null) return obj[key];
  }
  return undefined;
}

function asArray(value) {
  return Array.isArray(value) ? value : [];
}

function asDirection(value) {
  if (value === 0 || value === 1) return value;
  if (value === "0" || value === "1") return Number(value);
  return null;
}

function asEpoch(value) {
  if (typeof value === "number" && Number.isFinite(value)) return Math.trunc(value);
  if (typeof value === "string" && value.trim()) {
    const parsed = Number(value);
    if (Number.isFinite(parsed)) return Math.trunc(parsed);
  }
  return null;
}

function scheduleRelationship(value) {
  if (value == null || value === "") return "SCHEDULED";
  if (typeof value === "number") {
    return (
      {
        0: "SCHEDULED",
        1: "SKIPPED",
        2: "NO_DATA",
        3: "CANCELED",
      }[value] || String(value)
    );
  }
  return String(value).trim().toUpperCase();
}
