use axum::{
    extract::multipart::MultipartError,
    http::StatusCode,
    response::{IntoResponse, Response},
};

use crate::{MAX_UPLOAD_BYTES, items::ItemError};

#[derive(Debug, thiserror::Error)]
pub enum AppError {
    #[error("not found")]
    NotFound,
    #[error("{0}")]
    BadRequest(String),
    #[error("{0}")]
    Forbidden(String),
    #[error("{0}")]
    Conflict(String),
    #[error("the upload is over {} MB", MAX_UPLOAD_BYTES / (1024 * 1024))]
    TooLarge,
    #[error(transparent)]
    Db(#[from] sqlx::Error),
    #[error(transparent)]
    Io(#[from] std::io::Error),
    #[error(transparent)]
    Internal(#[from] anyhow::Error),
}

impl From<ItemError> for AppError {
    fn from(error: ItemError) -> Self {
        match error {
            ItemError::NotFound => Self::NotFound,
            ItemError::LockedByUser => Self::Conflict(error.to_string()),
            ItemError::Db(error) => Self::Db(error),
        }
    }
}

impl From<MultipartError> for AppError {
    fn from(error: MultipartError) -> Self {
        match error.status() {
            StatusCode::PAYLOAD_TOO_LARGE => Self::TooLarge,
            _ => Self::BadRequest(error.to_string()),
        }
    }
}

impl IntoResponse for AppError {
    fn into_response(self) -> Response {
        let status = match &self {
            Self::NotFound => StatusCode::NOT_FOUND,
            Self::BadRequest(_) => StatusCode::BAD_REQUEST,
            Self::Forbidden(_) => StatusCode::FORBIDDEN,
            Self::Conflict(_) => StatusCode::CONFLICT,
            Self::TooLarge => StatusCode::PAYLOAD_TOO_LARGE,
            Self::Db(_) | Self::Io(_) | Self::Internal(_) => {
                tracing::error!(error = %format!("{self:#}"), "internal error");
                return (StatusCode::INTERNAL_SERVER_ERROR, "internal error").into_response();
            }
        };
        (status, self.to_string()).into_response()
    }
}

#[cfg(test)]
mod tests {
    use axum::{Router, body::Body, extract::{DefaultBodyLimit, Multipart}, http::Request, routing::post};
    use tower::ServiceExt;

    use super::*;

    #[tokio::test]
    async fn an_upload_over_the_limit_is_too_large() {
        async fn upload(mut form: Multipart) -> Result<(), AppError> {
            while let Some(field) = form.next_field().await? {
                field.bytes().await?;
            }
            Ok(())
        }
        let status = async |audio: &str| {
            let body = format!("--x\r\nContent-Disposition: form-data; name=\"audio\"\r\n\r\n{audio}\r\n--x--\r\n");
            let request = Request::post("/").header("content-type", "multipart/form-data; boundary=x").body(Body::from(body));
            let app: Router = Router::new().route("/", post(upload)).layer(DefaultBodyLimit::max(200));
            app.oneshot(request.unwrap()).await.unwrap().status()
        };
        assert_eq!(status("short").await, StatusCode::OK);
        assert_eq!(status(&"x".repeat(300)).await, StatusCode::PAYLOAD_TOO_LARGE);
    }
}
