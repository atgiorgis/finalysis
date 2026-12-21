// Reads the printed text of one image with macOS's own text recognition (the Vision framework), on this computer.
// Run by MacVisionReader as: /usr/bin/osascript -l JavaScript -e <this file's text> <the image's path>.
// Prints one line of JSON: {"ok":true,"revision":N,"lines":[...]} or {"ok":false}. Reads nothing but that file,
// writes nothing, and makes no network request. Phase 10 step 10-19, docs/plans/phase-10.md §25.
ObjC.import('Foundation');
ObjC.import('Vision');
function run(argv) {
  if (argv.length !== 1) {
    return JSON.stringify({ok: false});
  }
  var request = $.VNRecognizeTextRequest.alloc.init;
  request.recognitionLevel = 0; // accurate
  request.usesLanguageCorrection = false; // what was printed, not what a dictionary prefers
  request.recognitionLanguages = $.NSArray.arrayWithObject('en-US');
  var handler = $.VNImageRequestHandler.alloc.initWithURLOptions(
      $.NSURL.fileURLWithPath(argv[0]), $.NSDictionary.dictionary);
  if (!handler.performRequestsError($.NSArray.arrayWithObject(request), null)) {
    return JSON.stringify({ok: false});
  }
  var results = request.results;
  var lines = [];
  for (var i = 0; i < results.count; i++) {
    var candidates = results.objectAtIndex(i).topCandidates(1);
    if (candidates.count > 0) {
      lines.push(ObjC.unwrap(candidates.objectAtIndex(0).string));
    }
  }
  return JSON.stringify({ok: true, revision: Number(request.revision), lines: lines});
}
