CREATE TABLE complaint_analysis (
    id VARCHAR(36) PRIMARY KEY,
    content TEXT NOT NULL CHECK (char_length(content) BETWEEN 1 AND 8000),
    category VARCHAR(32) NOT NULL CHECK (category IN ('PRODUCT_QUALITY','AFTER_SALES_SERVICE','LOGISTICS','BILLING','SERVICE_ATTITUDE','OTHER')),
    summary VARCHAR(300) NOT NULL,
    missing_information TEXT NOT NULL,
    model_name VARCHAR(200) NOT NULL,
    prompt_version VARCHAR(80) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_complaint_analysis_created_at ON complaint_analysis (created_at);
