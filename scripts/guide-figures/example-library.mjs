/**
 * The example Library's folders, Locations and albums, the same in every figure. A Location or an album holds the photos of its
 * `folder`.
 */

export const ROAD_TRIP = "Family Road Trip"

export const FOLDERS = [
    "Christmas at Grandma’s",
    "Summer Vacation in Lake Tahoe",
    "Easter at Home",
    "Emma’s First Day of School",
    "Backyard BBQs",
    "Thanksgiving Reunion",
    "Dad’s Birthday",
    ROAD_TRIP,
    "Sophie’s Graduation",
    "Snow Days & Winter Fun",
]

export const LOCATIONS = [
    {
        name: "Lake Tahoe",
        latitude: 39.0968,
        longitude: -120.0324,
        folder: "Summer Vacation in Lake Tahoe",
    },
    {
        name: "Yosemite National Park",
        latitude: 37.8651,
        longitude: -119.5383,
        folder: ROAD_TRIP,
    },
    {
        name: "Grandma’s House",
        latitude: 38.5816,
        longitude: -121.4944,
        folder: "Christmas at Grandma’s",
    },
    {
        name: "Santa Monica Beach",
        latitude: 34.0083,
        longitude: -118.4988,
        folder: "Easter at Home",
    },
    {
        name: "Central Park",
        latitude: 40.7829,
        longitude: -73.9654,
        folder: "Sophie’s Graduation",
    },
    {
        name: "Disneyland",
        latitude: 33.8121,
        longitude: -117.919,
        folder: "Dad’s Birthday",
    },
    {
        name: "The Family Cabin",
        latitude: 44.0582,
        longitude: -121.3153,
        folder: "Thanksgiving Reunion",
    },
    {
        name: "San Francisco",
        latitude: 37.7749,
        longitude: -122.4194,
        folder: "Emma’s First Day of School",
    },
    {
        name: "Rocky Mountains",
        latitude: 40.3428,
        longitude: -105.6836,
        folder: "Snow Days & Winter Fun",
    },
    {
        name: "Cape Cod",
        latitude: 41.6688,
        longitude: -70.2962,
        folder: "Backyard BBQs",
    },
]

export const ALBUMS = [
    { name: "Growing Up Together", folder: "Emma’s First Day of School" },
    { name: "Family Favorites", folder: "Thanksgiving Reunion" },
    { name: "Our Little Adventures", folder: ROAD_TRIP },
    { name: "Home Sweet Home", folder: "Easter at Home" },
    { name: "Birthday Celebrations", folder: "Dad’s Birthday" },
    { name: "Summer Memories", folder: "Summer Vacation in Lake Tahoe" },
    { name: "The Early Years", folder: "Sophie’s Graduation" },
    { name: "Holidays Together", folder: "Christmas at Grandma’s" },
    { name: "Weekend Getaways", folder: "Snow Days & Winter Fun" },
    { name: "Everyday Moments", folder: "Backyard BBQs" },
]
