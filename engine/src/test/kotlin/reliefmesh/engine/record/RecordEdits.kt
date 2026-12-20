package reliefmesh.engine.record

/*
 * Random histories for each record type: how a record is created, and the
 * signed edits phones may make to it. Shared by the law, codec, version,
 * signature and sync tests.
 */

private val home = Location.ofDegrees(14.5995, 120.9842)
private val shelter = Location.ofDegrees(14.6091, 121.0223)

val rescueEdits: List<Edit<RescueRequest>> = listOf(
    Edit("status=IN_PROGRESS") { r, a -> r.withStatus(RescueStatus.IN_PROGRESS, a) },
    Edit("status=RESOLVED") { r, a -> r.withStatus(RescueStatus.RESOLVED, a) },
    Edit("people=5") { r, a -> r.withPeopleCount(5, a) },
    Edit("people=2") { r, a -> r.withPeopleCount(2, a) },
    Edit("note=roof") { r, a -> r.withNote("on the roof", a) },
    Edit("location=shelter") { r, a -> r.withLocation(shelter, a) },
    Edit("+insulin") { r, a -> r.withNeed("insulin", a) },
    Edit("-insulin") { r, a -> r.withoutNeed("insulin", a) },
    Edit("+water") { r, a -> r.withNeed("water", a) },
    Edit("-water") { r, a -> r.withoutNeed("water", a) },
)

val rescueRequests = phoneHistories(
    create = { author -> RescueRequest.create(author, home, peopleCount = 3, needs = listOf("water")) },
    edits = rescueEdits,
    merge = RescueRequest::merge,
)

val personEdits: List<Edit<MissingPerson>> = listOf(
    Edit("status=FOUND_SAFE") { p, a -> p.withStatus(PersonStatus.FOUND_SAFE, a) },
    Edit("status=FOUND_INJURED") { p, a -> p.withStatus(PersonStatus.FOUND_INJURED, a) },
    Edit("age=35") { p, a -> p.withAge(35, a) },
    Edit("name=Maria L.") { p, a -> p.withName("Maria L.", a) },
    Edit("description=red jacket") { p, a -> p.withDescription("red jacket", a) },
    Edit("lastSeen=shelter") { p, a -> p.withLastSeen(shelter, a) },
)

val missingPersons = phoneHistories(
    create = { author -> MissingPerson.create(author, "Maria Lopez", home, age = 34) },
    edits = personEdits,
    merge = MissingPerson::merge,
)

val resourceEdits: List<Edit<ResourcePoint>> = listOf(
    Edit("closed") { r, a -> r.withOpen(false, a) },
    Edit("open") { r, a -> r.withOpen(true, a) },
    Edit("kind=SHELTER") { r, a -> r.withKind(ResourceKind.SHELTER, a) },
    Edit("name=Gym B") { r, a -> r.withName("Gym B", a) },
    Edit("location=home") { r, a -> r.withLocation(home, a) },
    Edit("+blankets") { r, a -> r.withSupply("blankets", a) },
    Edit("-blankets") { r, a -> r.withoutSupply("blankets", a) },
    Edit("-water") { r, a -> r.withoutSupply("water", a) },
    Edit("+water") { r, a -> r.withSupply("water", a) },
)

val resourcePoints = phoneHistories(
    create = { author -> ResourcePoint.create(author, ResourceKind.WATER, "School gym", shelter, listOf("water")) },
    edits = resourceEdits,
    merge = ResourcePoint::merge,
)
