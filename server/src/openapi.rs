//! The `/api` routes and their OpenAPI document, generated from the handlers and their types. The apps
//! generate their clients from the copy in `server/openapi.json`, which a test keeps up to date.

use aide::{
    axum::{
        ApiRouter,
        routing::{get_with, post_with, put_with},
    },
    generate,
    openapi::{Encoding, Info, MediaType, OpenApi, ReferenceOr, RequestBody, Response, SchemaObject, SecurityScheme, Server},
    operation::OperationOutput,
    transform::TransformOperation,
};
use axum::{Json, Router, extract::Path, routing::get};
use chrono::{DateTime, FixedOffset};
use schemars::{
    JsonSchema, Schema, SchemaGenerator, json_schema,
    generate::SchemaSettings,
    transform::RecursiveTransform,
};
use serde_json::{Map, Value, json};
use uuid::Uuid;

use crate::{AppState, api, db::Capture, error::AppError, events};

const DESCRIPTION: &str = "Every route needs `Authorization: Bearer <key>`. The body of an error is a plain-text message \
    meant to be shown as is. Any route may also answer `500`, and those with a JSON body `413` (over 50 MB).";

/// 3.0 rather than the 3.1 of aide: the Kotlin generator reads it better.
const OPENAPI_VERSION: &str = "3.0.3";

const SCHEMAS: &str = "#/components/schemas/";

/// Every `/api` route, and the document that describes them.
pub fn router() -> Router<AppState> {
    let (router, document) = describe();
    router.route("/api/openapi.json", get(move || async move { Json(document) }))
}

fn describe() -> (Router<AppState>, Value) {
    generate::in_context(|ctx| {
        let mut settings = SchemaSettings::openapi3().for_serialize();
        settings.definitions_path = SCHEMAS.trim_start_matches('#').into();
        // First: the transforms of `openapi3` rewrite what it looks for.
        settings.transforms.insert(0, Box::new(RecursiveTransform(simplify)));
        ctx.schema = SchemaGenerator::new(settings);
    });
    let mut api = OpenApi {
        info: Info {
            title: "koun".into(),
            description: Some(DESCRIPTION.into()),
            version: env!("CARGO_PKG_VERSION").into(),
            ..Info::default()
        },
        servers: vec![Server { url: "/".into(), ..Server::default() }],
        ..OpenApi::default()
    };
    let router = ApiRouter::new().nest("/api", routes()).finish_api_with(&mut api, |api| {
        let key = SecurityScheme::Http {
            scheme: "bearer".into(),
            bearer_format: None,
            description: Some("`KOUN_API_KEY` (the user) or `KOUN_AGENT_API_KEY` (an agent).".into()),
            extensions: Default::default(),
        };
        api.security_scheme("key", key).security_requirement("key")
    });
    let mut document = serde_json::to_value(api).expect("the document is plain JSON");
    finish(&mut document);
    (router, document)
}

fn routes() -> ApiRouter<AppState> {
    ApiRouter::new()
        .api_route(
            "/captures",
            get_with(api::list_captures, |op| {
                operation(op, "listCaptures", "The latest captures, newest first, at most 200")
            })
            .post_with(api::create_capture, |op| {
                let op = operation(op, "createCapture", "Upload a voice message")
                    .description("Sending the same `id` twice is a no-op, so clients can retry freely.")
                    .response_with::<200, Json<Capture>, _>(|r| r.description("Already known"))
                    .response_with::<201, Json<Capture>, _>(|r| r.description("Created"));
                let op = error::<400>(upload_body(op), "A field is missing or invalid");
                error::<413>(op, "The upload is over 50 MB")
            }),
        )
        .api_route(
            "/captures/{id}",
            get_with(api::get_capture, |op| on_capture(op, "getCapture", "A capture, with its items and its history"))
                .delete_with(api::delete_capture, |op| {
                    let op = on_capture(op, "deleteCapture", "Delete a capture whose processing failed")
                        .response_with::<204, (), _>(|r| r.description("Deleted, with its audio and its history"));
                    let op = error::<403>(op, "Only the user deletes a capture");
                    error::<409>(op, "The processing of the capture has not failed")
                }),
        )
        .api_route(
            "/captures/{id}/audio",
            get_with(api::get_audio, |op| {
                on_capture(op, "getCaptureAudio", "The audio of a capture")
                    .description("Supports HTTP range requests (`Range`, answered with `206`).")
                    .response_with::<200, Audio, _>(|r| r.description("The whole file"))
                    .response_with::<206, Audio, _>(|r| r.description("The range asked for"))
                    .response_with::<416, (), _>(|r| r.description("The range is outside the file"))
            }),
        )
        .api_route(
            "/captures/{id}/retry",
            post_with(api::retry_capture, |op| {
                on_capture(op, "retryCapture", "Transcribe and classify a capture again, from scratch")
                    .response_with::<202, (), _>(|r| r.description("Back in the queue, without its items"))
            }),
        )
        .api_route(
            "/captures/{id}/items",
            post_with(api::create_item, |op| {
                let op = on_capture(op, "createItem", "Add an item to a capture")
                    .response_with::<201, Json<api::Created>, _>(|r| r.description("Created"));
                error::<422>(op, "The body does not match")
            }),
        )
        .api_route(
            "/captures/{id}/question",
            post_with(api::set_question, |op| {
                let op = on_capture(op, "setQuestion", "Set or clear the question for the user on a capture")
                    .response_with::<204, (), _>(|r| r.description("Done"));
                error::<422>(op, "The body does not match")
            }),
        )
        .api_route(
            "/captures/{id}/messages",
            post_with(api::send_message, |op| {
                let op = on_capture(op, "sendMessage", "Write to the reviewer about a capture")
                    .description("The reviewer's reply is added to the capture's `messages`; a `capture` event announces it.")
                    .response_with::<202, (), _>(|r| r.description("The reviewer will read it"));
                let op = error::<400>(op, "`id` is not a UUID, or the message is empty");
                let op = error::<403>(op, "Only the user writes to the reviewer");
                let op = error::<409>(op, "No reviewer is configured");
                error::<422>(op, "The body does not match")
            }),
        )
        .api_route(
            "/items",
            get_with(api::list_items, |op| {
                let op = operation(op, "listItems", "The items dated between two days")
                    .description("Active or done, by date then time (items without a time first).");
                error::<400>(op, "A date is invalid, or the range is empty or over 366 days")
            }),
        )
        .api_route(
            "/items/{id}",
            put_with(api::update_item, |op| {
                error::<422>(change_item(op, "updateItem", "Replace the content of an item"), "The body does not match")
            }),
        )
        .api_route(
            "/items/{id}/complete",
            post_with(api::complete_item, |op| {
                error::<422>(change_item(op, "completeItem", "Mark an item as done"), "The body does not match")
            }),
        )
        .api_route(
            "/items/{id}/cancel",
            post_with(api::cancel_item, |op| {
                error::<422>(change_item(op, "cancelItem", "Cancel an item"), "The body does not match")
            }),
        )
        .api_route(
            "/items/{id}/reopen",
            post_with(api::reopen_item, |op| {
                error::<422>(change_item(op, "reopenItem", "Make a closed item active again"), "The body does not match")
            }),
        )
        .api_route(
            "/reviews/run",
            post_with(api::run_review, |op| {
                operation(op, "runReview", "Review the pending captures now instead of waiting for the next batch")
                    .response_with::<202, (), _>(|r| r.description("The review starts"))
            }),
        )
        .api_route(
            "/reviewer",
            get_with(api::reviewer_status, |op| operation(op, "getReviewer", "Whether a reviewer is set up, and what it is doing")),
        )
        .api_route(
            "/reviews/{id}",
            get_with(api::get_review, |op| {
                let op = operation(op, "getReview", "A review, with its captures").input::<Path<ReviewPath>>();
                let op = error::<400>(op, "`id` is not a number");
                error::<404>(op, "Unknown review")
            }),
        )
        .api_route("/now", get_with(api::now, |op| operation(op, "getNow", "What is left to do, grouped by when")))
        .api_route(
            "/events",
            get_with(events::stream, |op| {
                operation(op, "streamEvents", "Live updates, as server-sent events")
                    .description(EVENTS)
                    .response_with::<200, EventStream, _>(|r| r.description("A stream that ends when the server stops"))
            }),
        )
        .api_route(
            "/schema/item",
            get_with(api::item_schema, |op| operation(op, "getItemSchema", "The JSON schema of an item, for agents")),
        )
}

const EVENTS: &str = r#"Announces every change, so clients reload what they show instead of polling. Each event has a name and JSON data:

- `capture`, `{"type": "capture", "id": "58925cdd-1c5e-4a22-98b5-785da604a823"}`: the status, transcript, question, messages or journal of a capture changed.
- `item`, `{"type": "item", "id": 72, "capture_id": "58925cdd-1c5e-4a22-98b5-785da604a823"}`: an item was created or changed. `capture_id` may be `null`.
- `review`, `{"type": "review", "id": 6}`: a review started or ended.
- `resync`, `{}`: the client was too slow and missed events, it should reload everything.

Comment lines keep the connection open. Reconnect when the stream ends."#;

/// The handlers take `id` as a plain value, which has no name to document.
#[derive(JsonSchema)]
#[schemars(inline)]
#[expect(dead_code, reason = "only describes the parameter")]
struct CapturePath {
    id: Uuid,
}

#[derive(JsonSchema)]
#[schemars(inline)]
#[expect(dead_code, reason = "only describes the parameter")]
struct ItemPath {
    id: i64,
}

#[derive(JsonSchema)]
#[schemars(inline)]
#[expect(dead_code, reason = "only describes the parameter")]
struct ReviewPath {
    id: i64,
}

// What `api::create_capture` reads.
#[derive(JsonSchema)]
#[schemars(inline)]
#[expect(dead_code, reason = "only describes the form")]
struct UploadForm {
    /// Chosen by the client.
    id: Uuid,
    /// With the offset of the device, e.g. `2026-12-28T23:30:00+01:00`.
    recorded_at: DateTime<FixedOffset>,
    /// `audio/mp4`, `audio/wav`, `audio/mpeg`, `audio/ogg` or `audio/webm`; without one of these content types, the
    /// extension of the file name tells the format.
    #[schemars(extend("format" = "binary"))]
    audio: String,
}

fn operation<'a>(op: TransformOperation<'a>, id: &str, summary: &str) -> TransformOperation<'a> {
    op.id(id).summary(summary).response_with::<401, (), _>(|r| r.description("Missing or wrong key"))
}

fn error<'a, const STATUS: u16>(op: TransformOperation<'a>, description: &str) -> TransformOperation<'a> {
    op.response_with::<STATUS, AppError, _>(|r| r.description(description))
}

fn on_capture<'a>(op: TransformOperation<'a>, id: &str, summary: &str) -> TransformOperation<'a> {
    let op = operation(op, id, summary).input::<Path<CapturePath>>();
    error::<404>(error::<400>(op, "`id` is not a UUID"), "Unknown capture")
}

fn change_item<'a>(op: TransformOperation<'a>, id: &str, summary: &str) -> TransformOperation<'a> {
    let op = operation(op, id, summary).input::<Path<ItemPath>>();
    let op = error::<404>(error::<400>(op, "`id` is not a number"), "Unknown item");
    error::<409>(op, "The user changed this item, agents can no longer modify it")
}

fn upload_body(mut op: TransformOperation<'_>) -> TransformOperation<'_> {
    let schema = generate::in_context(|ctx| ctx.schema.subschema_for::<UploadForm>());
    let audio = Encoding { content_type: Some("audio/mp4".into()), ..Encoding::default() };
    let form = MediaType {
        encoding: [("audio".to_owned(), audio)].into_iter().collect(),
        ..media_type(schema)
    };
    op.inner_mut().request_body = Some(ReferenceOr::Item(RequestBody {
        content: [("multipart/form-data".to_owned(), form)].into_iter().collect(),
        required: true,
        ..RequestBody::default()
    }));
    op
}

fn media_type(json_schema: Schema) -> MediaType {
    MediaType {
        schema: Some(SchemaObject { json_schema, example: None, external_docs: None }),
        ..MediaType::default()
    }
}

fn content(name: &str, schema: Schema) -> Response {
    Response { content: [(name.to_owned(), media_type(schema))].into_iter().collect(), ..Response::default() }
}

impl OperationOutput for AppError {
    type Inner = Self;

    fn operation_response(_: &mut generate::GenContext, _: &mut aide::openapi::Operation) -> Option<Response> {
        Some(content("text/plain", json_schema!({ "type": "string" })))
    }
}

struct Audio;

impl OperationOutput for Audio {
    type Inner = Self;

    fn operation_response(_: &mut generate::GenContext, _: &mut aide::openapi::Operation) -> Option<Response> {
        Some(content("audio/*", json_schema!({ "type": "string", "format": "binary" })))
    }
}

struct EventStream;

impl OperationOutput for EventStream {
    type Inner = Self;

    fn operation_response(_: &mut generate::GenContext, _: &mut aide::openapi::Operation) -> Option<Response> {
        Some(content("text/event-stream", json_schema!({ "type": "string" })))
    }
}

/// Rewrites what schemars generates into the forms client generators handle.
fn simplify(schema: &mut Schema) {
    // The format of unsigned integers is not a standard one.
    if schema.get("format").and_then(Value::as_str).is_some_and(|format| format.starts_with("uint")) {
        schema.remove("format");
    }
    // Next to a `$ref`, a description would make it an `allOf`, hence a wrapper type in the clients.
    if let Some(reference) = schema.get("$ref").cloned() {
        *schema = json_schema!({ "$ref": reference });
    }
    // An optional reference.
    if let Some([reference, null]) = schema.get("anyOf").and_then(Value::as_array).map(Vec::as_slice)
        && null["type"] == "null"
    {
        let reference = reference.clone();
        schema.remove("anyOf");
        schema.insert("type".into(), "object".into());
        schema.insert("allOf".into(), json!([reference]));
        schema.insert("nullable".into(), true.into());
    }
    merge_documented_values(schema);
}

/// schemars gives each documented value of an enum its own schema; the generators need a single `enum`.
fn merge_documented_values(schema: &mut Schema) {
    let Some(variants) = schema.get("oneOf").and_then(Value::as_array) else { return };
    let mut values = Vec::new();
    let mut notes = Vec::new();
    for variant in variants {
        if let Some(value) = variant.get("const") {
            if let Some(note) = variant["description"].as_str() {
                notes.push(format!("- `{}`: {note}", value.as_str().unwrap_or_default()));
            }
            values.push(value.clone());
        } else if let Some(Value::Array(group)) = variant.get("enum") {
            values.extend(group.iter().cloned());
        } else {
            return;
        }
    }
    let description = schema.get("description").and_then(Value::as_str).map(|text| format!("{text}\n\n")).unwrap_or_default();
    schema.remove("oneOf");
    schema.insert("type".into(), "string".into());
    schema.insert("enum".into(), Value::Array(values));
    schema.insert("description".into(), format!("{description}{}", notes.join("\n")).into());
}

/// What aide and schemars cannot express.
fn finish(document: &mut Value) {
    document["openapi"] = OPENAPI_VERSION.into();
    if let Some(schemas) = document["components"]["schemas"].as_object_mut() {
        name_item_types(schemas);
        schemas.sort_keys();
    }
    let paths = document["paths"].as_object_mut().into_iter().flat_map(Map::values_mut);
    for operation in paths.filter_map(Value::as_object_mut).flat_map(Map::values_mut) {
        let Some(responses) = operation["responses"].as_object_mut() else { continue };
        responses.sort_keys();
        for response in responses.values_mut().filter(|response| response["description"] == "") {
            response["description"] = "Success".into();
        }
    }
}

/// Gives each type of item its own schema (`TodoItem`…), told apart by `type`.
fn name_item_types(schemas: &mut Map<String, Value>) {
    let Some(Value::Array(variants)) = schemas.get_mut("Item").and_then(|item| item.get_mut("oneOf")).map(Value::take) else {
        return;
    };
    let mut references = Vec::new();
    let mut mapping = Map::new();
    for mut variant in variants {
        let tag = variant["properties"]["type"]["enum"][0].as_str().expect("items are tagged by type").to_owned();
        let name = format!("{}{}Item", tag[..1].to_uppercase(), &tag[1..]);
        // The server refuses unknown fields, but clients must accept those added later.
        if let Some(variant) = variant.as_object_mut() {
            variant.remove("additionalProperties");
        }
        references.push(json!({ "$ref": format!("{SCHEMAS}{name}") }));
        mapping.insert(tag, format!("{SCHEMAS}{name}").into());
        schemas.insert(name, variant);
    }
    let item = json!({
        "description": "What koun understood. Dates are local, written with their French weekday.",
        "oneOf": references,
        "discriminator": { "propertyName": "type", "mapping": mapping },
    });
    schemas.insert("Item".into(), item);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_committed_copy_is_up_to_date() {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/openapi.json");
        let current = format!("{:#}\n", describe().1);
        if std::env::var_os("UPDATE_OPENAPI").is_some() {
            std::fs::write(path, &current).unwrap();
        }
        assert!(
            std::fs::read_to_string(path).is_ok_and(|committed| committed == current),
            "server/openapi.json is out of date, regenerate it with: UPDATE_OPENAPI=1 SQLX_OFFLINE=true cargo test openapi"
        );
    }
}
