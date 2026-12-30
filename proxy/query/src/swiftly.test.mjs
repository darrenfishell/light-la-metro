import assert from "node:assert/strict";
import test from "node:test";
import { TRIP_DIR } from "./gtfs-index.js";
import { filterDepartures, normalizeTripUpdateFeeds } from "./swiftly.js";

const NOW = 1_800_000_000;

test("normalizes camelCase Swiftly JSON and keeps direction_id", () => {
  const snapshot = normalizeTripUpdateFeeds(
    [
      {
        header: { timestamp: NOW },
        entity: [
          {
            id: "t1",
            tripUpdate: {
              trip: { tripId: "t1", routeId: "802", directionId: 0 },
              stopTimeUpdate: [
                { stopId: "80211", departure: { time: NOW + 90 } },
                { stopId: "80212", arrival: { time: String(NOW + 180) } },
              ],
            },
          },
        ],
      },
    ],
    NOW,
  );

  assert.equal(snapshot.source, "swiftly");
  assert.equal(snapshot.departures.length, 2);
  assert.deepEqual(snapshot.departures[0], {
    route_id: "802",
    line: "B",
    direction_id: 0,
    stop_id: "80211",
    epoch_seconds: NOW + 90,
    live: true,
    cancelled: false,
  });
  assert.equal(snapshot.departures[1].stop_id, "80212");
  assert.equal(snapshot.departures[1].epoch_seconds, NOW + 180);
});

test("normalizes snake_case feeds and infers direction from trip_id", () => {
  const tripId = "65754203";
  assert.equal(TRIP_DIR[tripId], 0);

  const snapshot = normalizeTripUpdateFeeds(
    [
      {
        entity: [
          {
            trip_update: {
              trip: { trip_id: tripId, route_id: "801-13207" },
              stop_time_update: [
                { stop_id: "80122", departure: { time: NOW + 60 } },
                { stop_id: "801103", departure: { time: NOW + 600 } },
              ],
            },
          },
        ],
      },
    ],
    NOW,
  );

  assert.equal(snapshot.departures.length, 2);
  assert.equal(snapshot.departures[0].line, "A");
  assert.equal(snapshot.departures[0].direction_id, 0);
  assert.equal(snapshot.departures[0].route_id, "801-13207");
});

test("drops bus routes and skipped rail stops", () => {
  const snapshot = normalizeTripUpdateFeeds(
    [
      {
        entity: [
          {
            tripUpdate: {
              trip: { tripId: "bus", routeId: "720-13207", directionId: 1 },
              stopTimeUpdate: [{ stopId: "1", departure: { time: NOW + 30 } }],
            },
          },
          {
            tripUpdate: {
              trip: { tripId: "g", routeId: "901-13207", directionId: 1 },
              stopTimeUpdate: [{ stopId: "2378", departure: { time: NOW + 80 } }],
            },
          },
          {
            tripUpdate: {
              trip: { tripId: "e", routeId: "804", directionId: 1 },
              stopTimeUpdate: [
                { stopId: "80409", scheduleRelationship: "SKIPPED", departure: { time: NOW + 40 } },
                { stopId: "80122", departure: { time: NOW + 80 } },
              ],
            },
          },
        ],
      },
    ],
    NOW,
  );

  assert.equal(snapshot.departures.length, 1);
  assert.equal(snapshot.departures[0].line, "E");
  assert.equal(snapshot.departures[0].stop_id, "80122");
});

test("marks canceled trips and filters station routes", () => {
  const snapshot = normalizeTripUpdateFeeds(
    [
      {
        entities: [
          {
            tripUpdate: {
              trip: {
                tripId: "cxl",
                routeId: "805",
                directionId: 0,
                scheduleRelationship: "CANCELED",
              },
              stopTimeUpdate: [{ stopId: "80214", departure: { time: NOW + 120 } }],
            },
          },
          {
            tripUpdate: {
              trip: { tripId: "b", routeId: "802", directionId: 1 },
              stopTimeUpdate: [{ stopId: "80211", departure: { time: NOW + 45 } }],
            },
          },
        ],
      },
    ],
    NOW,
  );

  assert.equal(snapshot.departures.find((d) => d.line === "D")?.cancelled, true);

  const filtered = filterDepartures(snapshot, new Set(["802"]), new Set(["80211"]));
  assert.equal(filtered.departures.length, 1);
  assert.equal(filtered.departures[0].route_id, "802");
});

test("infers rail direction from an unambiguous last stop", () => {
  const snapshot = normalizeTripUpdateFeeds(
    [
      {
        entity: [
          {
            tripUpdate: {
              trip: { tripId: "unknown-trip", routeId: "802" },
              stopTimeUpdate: [
                { stopId: "80211", departure: { time: NOW + 50 } },
                { stopId: "80214", departure: { time: NOW + 400 } },
              ],
            },
          },
        ],
      },
    ],
    NOW,
  );

  assert.equal(snapshot.departures[0].direction_id, 0);
});
