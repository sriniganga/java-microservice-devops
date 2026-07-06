variable "aws_region" {
  description = "AWS region"
  type        = string
  default     = "ap-south-1"
}

variable "cluster_name" {
  description = "EKS cluster name"
  type        = string
  default     = "devops-demo-eks"
}

variable "kubernetes_version" {
  type    = string
  default = "1.29"
}
